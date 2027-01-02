package spend.money;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;

/**
 * The SQLite database: schema, views and small query helpers. One connection, used only from the
 * synchronized methods of Store.
 */
public final class Database {
    public static final int VERSION = 2;

    private static final String SCHEMA = """
            CREATE TABLE accounts (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE);
            CREATE TABLE categories (
              id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE,
              kind TEXT NOT NULL CHECK (kind IN ('spend', 'income', 'transfer')),
              parent_id INTEGER REFERENCES categories (id), built_in INTEGER NOT NULL);
            CREATE TABLE merchants (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, name TEXT NOT NULL);
            CREATE TABLE category_rules (
              keyword TEXT PRIMARY KEY, category_id INTEGER NOT NULL REFERENCES categories (id));
            CREATE TABLE imports (
              id INTEGER PRIMARY KEY, kind TEXT NOT NULL, account_id INTEGER REFERENCES accounts (id),
              file TEXT NOT NULL, imported_at TEXT NOT NULL, row_count INTEGER NOT NULL);
            CREATE TABLE transactions (
              id TEXT PRIMARY KEY, date TEXT NOT NULL, pence INTEGER NOT NULL, description TEXT NOT NULL,
              account_id INTEGER NOT NULL REFERENCES accounts (id),
              merchant_id INTEGER NOT NULL REFERENCES merchants (id),
              category_id INTEGER NOT NULL REFERENCES categories (id),
              import_id INTEGER REFERENCES imports (id),
              categorised_by TEXT NOT NULL CHECK (categorised_by IN ('prediction', 'rule', 'user', 'transfer')));
            CREATE TABLE transfers (
              out_id TEXT PRIMARY KEY REFERENCES transactions (id) ON DELETE CASCADE,
              in_id TEXT NOT NULL UNIQUE REFERENCES transactions (id) ON DELETE CASCADE);
            CREATE TABLE products (
              id INTEGER PRIMARY KEY, merchant_id INTEGER NOT NULL REFERENCES merchants (id),
              key TEXT NOT NULL, name TEXT NOT NULL, UNIQUE (merchant_id, key));
            CREATE TABLE receipts (
              id TEXT PRIMARY KEY, merchant_id INTEGER NOT NULL REFERENCES merchants (id), date TEXT NOT NULL,
              import_id INTEGER REFERENCES imports (id),
              transaction_id TEXT REFERENCES transactions (id) ON DELETE SET NULL);
            CREATE TABLE receipt_items (
              id TEXT PRIMARY KEY, receipt_id TEXT NOT NULL REFERENCES receipts (id) ON DELETE CASCADE,
              product_id INTEGER NOT NULL REFERENCES products (id),
              category_id INTEGER REFERENCES categories (id),
              quantity INTEGER NOT NULL, pence INTEGER NOT NULL, saved INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE budgets (
              category_id INTEGER PRIMARY KEY REFERENCES categories (id), pence INTEGER NOT NULL,
              first_month TEXT, last_month TEXT, recurring INTEGER NOT NULL DEFAULT 1, changed TEXT NOT NULL DEFAULT '');
            CREATE INDEX transactions_by_date ON transactions (date);
            CREATE INDEX transactions_by_category ON transactions (category_id, date);
            CREATE INDEX transactions_by_merchant ON transactions (merchant_id, date);
            CREATE VIEW spend_lines AS
              SELECT t.id, t.date, substr(t.date, 1, 7) AS month, t.pence, t.pence
                       + COALESCE((SELECT SUM(r.pence) FROM refunds r WHERE r.payment_id = t.id), 0)
                       - COALESCE((SELECT r.pence FROM refunds r WHERE r.refund_id = t.id), 0) AS counted,
                     t.description, t.categorised_by,
                     a.name AS account, m.name AS merchant, c.name AS category, c.kind, p.name AS parent
              FROM transactions t
              JOIN accounts a ON a.id = t.account_id
              JOIN merchants m ON m.id = t.merchant_id
              JOIN categories c ON c.id = t.category_id
              LEFT JOIN categories p ON p.id = c.parent_id;
            CREATE VIEW spend_by_category_month AS
              SELECT month, category, parent, -SUM(counted) AS pence, COUNT(*) AS payments
              FROM spend_lines WHERE kind = 'spend' GROUP BY month, category, parent;
            CREATE VIEW spend_by_merchant_month AS
              SELECT month, merchant, -SUM(counted) AS pence, COUNT(*) AS payments
              FROM spend_lines WHERE kind = 'spend' GROUP BY month, merchant;
            """;

    private final Path file;
    private final Connection connection;

    public Database(Path path) throws IOException {
        file = path.toAbsolutePath();
        Files.createDirectories(file.getParent());
        try {
            connection = DriverManager.getConnection("jdbc:sqlite:" + file);
            run("PRAGMA foreign_keys = ON");
            // The dashboard and the personal agent tools may both have it open.
            run("PRAGMA busy_timeout = 5000");
        } catch (SQLException e) {
            throw new IOException("Cannot open " + file, e);
        }
    }

    /** 0 for a new file, 1 for the first SQLite layout. */
    public int version() {
        return (int) number("PRAGMA user_version");
    }

    public void createSchema() {
        for (String sql : SCHEMA.split(";"))
            if (!sql.isBlank()) run(sql);
        run("PRAGMA user_version = " + VERSION);
    }

    /** Views made before refunds were taken off are made again; they hold no data of their own. */
    public void renewViews() {
        if (number("SELECT COUNT(*) FROM pragma_table_info('spend_lines') WHERE name = 'counted'") > 0) return;
        for (String view : new String[] {"spend_by_category_month", "spend_by_merchant_month", "spend_lines"}) run("DROP VIEW IF EXISTS " + view);
        for (String sql : SCHEMA.split(";"))
            if (sql.strip().startsWith("CREATE VIEW")) run(sql);
    }

    /** Copies the database beside itself. Call only between transactions. */
    public void backup(String suffix) throws IOException {
        if (Files.exists(file) && Files.size(file) > 0)
            Files.copy(file, file.resolveSibling(file.getFileName() + suffix), StandardCopyOption.REPLACE_EXISTING);
    }

    /** The whole database as it is now, in one piece, whatever else has it open. */
    public byte[] snapshot() throws IOException {
        Path copy = Files.createTempFile(file.getParent(), "backup", ".tmp");
        try {
            Files.delete(copy); // SQLite makes it
            run("VACUUM INTO '" + copy.toString().replace("'", "''") + "'");
            return Files.readAllBytes(copy);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    /** Replaces everything in this database with what is in another file, in one step. */
    void replaceFrom(Path other) {
        try (Statement s = connection.createStatement()) {
            s.executeUpdate("restore from '" + other.toString().replace("'", "''") + "'"); // the driver's own command
        } catch (SQLException e) {
            throw new IllegalStateException("The backup could not be put back.", e);
        }
    }

    void close() {
        try {
            connection.close();
        } catch (SQLException e) {
            throw new IllegalStateException("The database could not be closed.", e);
        }
    }

    public interface Work<T> {
        public T run() throws IOException;
    }

    /** Everything inside either happens completely or not at all. */
    public <T> T transaction(Work<T> work) throws IOException {
        try {
            connection.setAutoCommit(false);
            try {
                T result = work.run();
                connection.commit();
                return result;
            } catch (IOException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IOException("Database error", e);
        }
    }

    public int run(String sql, Object... args) {
        try {
            if (args.length == 0) {
                try (Statement s = connection.createStatement()) {
                    s.execute(sql);
                    return Math.max(0, s.getUpdateCount());
                }
            }
            try (PreparedStatement s = prepare(sql, args)) {
                return s.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Database error: " + sql, e);
        }
    }

    /** Whole numbers come back as Long, whatever SQLite chose. */
    public List<Map<String, Object>> rows(String sql, Object... args) {
        try (PreparedStatement s = prepare(sql, args); ResultSet r = s.executeQuery()) {
            List<Map<String, Object>> out = new ArrayList<>();
            int columns = r.getMetaData().getColumnCount();
            while (r.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= columns; i++) {
                    Object v = r.getObject(i);
                    row.put(r.getMetaData().getColumnLabel(i), v instanceof Integer n ? (Object) n.longValue() : v);
                }
                out.add(row);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Database error: " + sql, e);
        }
    }

    /** The first column of the first row, or null. */
    public Object value(String sql, Object... args) {
        List<Map<String, Object>> found = rows(sql, args);
        return found.isEmpty() ? null : found.get(0).values().iterator().next();
    }

    public long number(String sql, Object... args) {
        return value(sql, args) instanceof Number n ? n.longValue() : 0;
    }

    private PreparedStatement prepare(String sql, Object[] args) throws SQLException {
        PreparedStatement s = connection.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
        return s;
    }
}
