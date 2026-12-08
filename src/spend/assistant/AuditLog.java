package spend.assistant;

import spend.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

/**
 * Append-only record of every personal agent request: who (role and session), which tool, the decision, why it was
 * refused, and how long it took. One JSON line per request.
 *
 * <p>Tamper-evident: each line carries the SHA-256 of the line before ({@code prev}) and of itself ({@code hash}), so
 * editing, removing or reordering a line breaks the chain, which {@link #verify} reports. Lines are only ever added.
 *
 * <p>Never written: tokens, amounts, payee or item words, category names or any answer. Arguments are reduced to their
 * shape ({@link #sanitized}); the request itself appears only as a keyed hash ({@code raw_intent_or_query_hash},
 * HMAC-SHA256 with the owner's token as key), so equal requests can be matched without the log revealing them.
 */
public final class AuditLog {
    public static final String FILE = "personal-agent-audit.jsonl";
    /** Records nothing: for tests and tools that are not serving. */
    public static final AuditLog NONE = new AuditLog();

    private final Path file;
    private final byte[] key;


    private AuditLog() {
        file = null;
        key = new byte[0];
    }

    public AuditLog(Path file, String secret) throws IOException {
        this.file = file;
        this.key = secret.getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(file.getParent());
    }

    public static Path in(Path dataDir) {
        return dataDir.resolve("audit").resolve(FILE);
    }

    /** One request's line. Values must already be safe to keep: see {@link #sanitized}. */
    public synchronized void record(String requestId, String session, String role, String intent, String tool,
                                    Map<String, Object> args, String decision, String denyReason, long latencyMs) {
        if (file == null) return;
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("timestamp", Instant.now().toString());
        e.put("request_id", requestId);
        e.put("session_id", session);
        e.put("role", role);
        e.put("raw_intent_or_query_hash", intent == null ? null : hmac(intent));
        e.put("tool_name", tool);
        e.put("sanitized_args", args);
        e.put("decision", decision);
        e.put("deny_reason", denyReason);
        e.put("latency_ms", latencyMs);
        // Locked, and chained to the file's real last line: another writer (a second copy of the server) may have added one.
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock ignored = ch.lock()) {
            String last = lastHash(ch);
            e.put("prev", last);
            String hash = sha256(Json.write(e));
            e.put("hash", hash);
            ch.write(ByteBuffer.wrap((Json.write(e) + "\n").getBytes(StandardCharsets.UTF_8)), ch.size());
        } catch (IOException ex) {
            System.out.println("Audit log not written: " + ex.getMessage());
        }
    }

    /** The hash on the file's last line ("" for an empty file), read from its end. */
    private static String lastHash(FileChannel ch) throws IOException {
        long size = ch.size();
        if (size == 0) return "";
        int n = (int) Math.min(size, 16 * 1024);
        ByteBuffer buf = ByteBuffer.allocate(n);
        ch.read(buf, size - n);
        String tail = new String(buf.array(), 0, buf.position(), StandardCharsets.UTF_8).stripTrailing();
        String line = tail.substring(tail.lastIndexOf('\n') + 1);
        return Json.parse(line) instanceof Map<?, ?> m && m.get("hash") instanceof String h ? h : "";
    }

    /**
     * The shape of a call's arguments, safe to keep: dates, months, choices, whole numbers and yes/no as given; lists as a
     * count; free text and amounts hidden. Keys are trimmed, and anything not in the tool's list is marked, not copied.
     */
    public static Map<String, Object> sanitized(String tool, Map<?, ?> args) {
        Map<String, Object> out = new LinkedHashMap<>();
        AgentPolicy.Tool t = AgentPolicy.TOOLS.get(tool);
        int n = 0;
        for (var e : args.entrySet()) {
            if (n++ >= 20) {
                out.put("_more", args.size() - 20);
                break;
            }
            String k = AgentPolicy.safe(String.valueOf(e.getKey()));
            AgentPolicy.Arg spec = t == null ? null : t.args().get(String.valueOf(e.getKey()));
            Object v = e.getValue();
            if (spec == null) out.put(k, "<unexpected>");
            else out.put(k, switch (spec.kind()) {
                case DATE -> v instanceof String s && s.strip().matches("\\d{4}-\\d{2}-\\d{2}") ? s.strip() : "<invalid>";
                case MONTH -> v instanceof String s && s.strip().matches("\\d{4}-\\d{2}") ? s.strip() : "<invalid>";
                case ENUM -> v instanceof String s && spec.values().contains(s.strip().toLowerCase(Locale.ROOT)) ? s.strip().toLowerCase(Locale.ROOT) : "<invalid>";
                case INT -> v instanceof Long || v instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e9 ? ((Number) v).longValue() : "<invalid>";
                case BOOL -> v instanceof Boolean ? v : "<text>";
                case WORDS -> v instanceof List<?> l ? "<" + l.size() + " words>" : v instanceof String ? "<1 word>" : "<invalid>";
                case TEXT -> "<text>";
                case AMOUNT -> "<redacted>";
            });
        }
        return out;
    }

    // ------------------------------------------------------------ reading

    /** Every line, oldest first. */
    public static List<Map<?, ?>> read(Path file) throws IOException {
        List<Map<?, ?>> out = new ArrayList<>();
        if (!Files.exists(file)) return out;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8))
            if (!line.isBlank() && Json.parse(line) instanceof Map<?, ?> m) out.add(m);
        return out;
    }

    /** Null when the chain is whole; otherwise the first line (counting from 1) that was changed, removed or moved. */
    public static String verify(Path file) throws IOException {
        if (!Files.exists(file)) return null;
        String prev = "";
        int n = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            n++;
            if (!(Json.parse(line) instanceof Map<?, ?> m)) return "line " + n + " is not a record";
            Map<Object, Object> body = new LinkedHashMap<>(m);
            Object hash = body.remove("hash");
            if (!prev.equals(body.get("prev"))) return "line " + n + " does not follow the line before (a line was removed, added or moved)";
            if (!sha256(Json.write(body)).equals(hash)) return "line " + n + " was changed";
            prev = (String) hash;
        }
        return null;
    }

    /** {@code spend.jar audit [--denied] [--last N] [--verify]}: the owner's view of recent requests. */
    public static void main(Path dataDir, String[] args) throws IOException {
        Path file = in(dataDir);
        boolean denied = false, verifyOnly = false;
        int lastN = 20;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--denied" -> denied = true;
                case "--verify" -> verifyOnly = true;
                case "--last" -> {
                    if (i + 1 >= args.length || !args[i + 1].matches("\\d{1,6}")) {
                        System.out.println("Usage: audit [--denied] [--last N] [--verify]");
                        return;
                    }
                    lastN = Integer.parseInt(args[++i]);
                }
                default -> {
                    System.out.println("Usage: audit [--denied] [--last N] [--verify]");
                    return;
                }
            }
        }
        String broken = verify(file);
        System.out.println(broken == null ? "Audit log chain: intact (" + file + ")" : "Audit log chain: BROKEN, " + broken);
        if (verifyOnly) return;
        List<Map<?, ?>> rows = new ArrayList<>(read(file));
        if (denied) rows.removeIf(r -> !"DENY".equals(r.get("decision")));
        for (Map<?, ?> r : rows.subList(Math.max(0, rows.size() - lastN), rows.size()))
            System.out.println(line(r));
        if (rows.isEmpty()) System.out.println(denied ? "No refused requests." : "No requests recorded yet.");
    }

    static String line(Map<?, ?> r) {
        return String.format(Locale.ROOT, "%s  %-5s %-6s %-16s %-6s %5sms  %s %s",
                r.get("timestamp"), r.get("role"), r.get("decision"), r.get("tool_name"),
                Objects.toString(r.get("deny_reason"), ""), r.get("latency_ms"),
                Json.write(r.get("sanitized_args")), "session=" + r.get("session_id"));
    }

    // ------------------------------------------------------------ hashing

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String hmac(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
