package spend.statements;

import spend.money.*;

import java.io.IOException;
import java.util.List;

/**
 * Statement PDFs the app can read, and the bank, account and country each belongs to. To add a bank,
 * write a reader like MonzoStatement (a matches and a parse method), add it here, and add a made-up
 * copy of its layout to the tests. docs/CONTRIBUTING-BANKS.md walks through it.
 */
public final class Statements {
    /**
     * What a statement held: only its transactions, and which account and country they belong to.
     * [opening]: the account's balance before the statement's first row, when the statement prints its
     * balances (null when it doesn't). It lets brought forward start from the money already there.
     */
    public record Read(String account, Country country, List<Csv.Row> rows, Long opening) {
        public Read(String account, Country country, List<Csv.Row> rows) {
            this(account, country, rows, null);
        }
    }

    /** What a reader that knows the balances returns. */
    public record Parsed(List<Csv.Row> rows, long opening) {}

    private Statements() { }

    /**
     * Reads a statement on this computer and prints what would be imported, with every name and number
     * hidden (letters as x, digits as 9) but amounts, dates and categories shown, so a reader can be
     * checked against a real statement without anyone seeing its details. Nothing is saved.
     */
    public static void check(java.nio.file.Path file, java.nio.file.Path saveTo) throws IOException {
        byte[] pdf = java.nio.file.Files.readAllBytes(file);
        String password = "";
        Read read;
        try {
            read = read(pdf, password);
        } catch (PdfText.NeedsPassword e) {
            java.io.Console console = System.console();
            if (console == null) throw new IOException("This PDF needs a password. Run it in a terminal.");
            char[] typed = console.readPassword("PDF password (not shown, not saved): ");
            if (typed == null) return;
            try {
                read = read(pdf, new String(typed));
            } finally {
                java.util.Arrays.fill(typed, '\0');
                java.util.Arrays.fill(pdf, (byte) 0);
            }
        }
        long in = 0, out = 0;
        StringBuilder report = new StringBuilder();
        for (Csv.Row r : read.rows()) {
            if (r.pence() > 0) in += r.pence(); else out -= r.pence();
            String description = Store.mask(r.description());
            report.append(String.format("%s  %14s  %-22s %s%n", r.date(), read.country().money(r.pence()),
                    Categories.categorise(read.country(), description, r.pence(), java.util.Map.of()), PdfText.mask(description)));
        }
        report.append(System.lineSeparator()).append(read.account() + " (" + read.country().label + "): " + read.rows().size() + " transactions, "
                + read.country().money(out) + " out, " + read.country().money(in) + " in. They agree with the statement's own totals.").append(System.lineSeparator());
        System.out.print(report);
        if (saveTo != null) java.nio.file.Files.writeString(saveTo, report);
    }

    /** @param password the statement's password, or null or empty when it has none */
    public static Read read(byte[] pdf, String password) throws IOException {
        String text = PdfText.text(pdf, password);
        if (HdfcStatement.matches(text)) {
            Parsed p = HdfcStatement.read(text);
            return new Read("HDFC savings", Country.INDIA, p.rows(), p.opening());
        }
        if (HdfcYearlyStatement.matches(text)) {
            Parsed p = HdfcYearlyStatement.read(text);
            return new Read("HDFC savings", Country.INDIA, p.rows(), p.opening());
        }
        if (CubStatement.matches(text)) {
            Parsed p = CubStatement.read(text);
            return new Read("CUB savings", Country.INDIA, p.rows(), p.opening());
        }
        if (MonzoStatement.matches(text)) {
            Parsed p = MonzoStatement.read(text);
            return new Read("Monzo", Country.UK, p.rows(), p.opening());
        }
        if (HsbcCurrent.matches(text))
            return new Read("HSBC debit", Country.UK, HsbcCurrent.parse(PdfText.textWithPaidIn(pdf, password)),
                    HsbcCurrent.opening(text));
        return new Read("HSBC Rewards credit card", Country.UK, HsbcCard.parse(text), HsbcCard.opening(text));
    }
}
