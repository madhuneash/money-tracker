package spend.statements;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.Console;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads statement PDFs on this machine. The layout view hides every value. */
public final class PdfText {
    /** Column headings and month names, which are not personal and are needed to understand a layout. */
    private static final Set<String> KEEP = Set.of(
            "date", "description", "details", "amount", "paid", "in", "out", "money", "balance", "type",
            "payment", "transaction", "received", "by", "us", "statement", "brought", "carried", "forward",
            "opening", "closing", "previous", "new", "cr", "dr",
            // Indian statement headings and transaction codes
            "narration", "particulars", "remarks", "withdrawal", "withdrawals", "deposit", "deposits", "debit",
            "credit", "txn", "tran", "value", "dt", "chq", "cheque", "ref", "no", "inr", "rs", "upi", "neft",
            "imps", "rtgs", "nach", "ach", "atm", "pos", "nwd", "atw", "int", "pd", "total", "summary", "page", "of",
            "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

    private static final Pattern WORD = Pattern.compile("\\p{L}+");

    public static String text(Path file, String password) throws IOException {
        try (PDDocument document = Loader.loadPDF(file.toFile(), password)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true); // keep each table row on one line
            return stripper.getText(document);
        }
    }

    /** The statement needs its password (again, when [wrong]); the page asks for it and sends it back. */
    public static final class NeedsPassword extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public NeedsPassword(boolean wrong) {
            super(wrong ? "That password did not open the statement. Try again."
                    : "This statement has a password. Enter it to read the statement.");
        }
    }

    /** Text of an uploaded PDF that has no password. */
    public static String text(byte[] pdf) {
        return text(pdf, "");
    }

    /**
     * Text of an uploaded PDF, opened with its password if it has one. Everything happens in memory: the
     * file and the password are never written anywhere.
     */
    public static String text(byte[] pdf, String password) {
        try (PDDocument document = Loader.loadPDF(pdf, password == null ? "" : password)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(document);
        } catch (InvalidPasswordException e) {
            throw new NeedsPassword(password != null && !password.isEmpty());
        } catch (IOException e) {
            throw new IllegalArgumentException("This file is empty or is not a readable PDF.");
        }
    }

    /** Follows an amount that sits in the "Paid in" column. */
    public static final String PAID_IN = "‡";

    /**
     * Like text, but marks amounts printed under "Paid in". Plain text loses the columns, so their
     * positions on the page are used.
     */
    public static String textWithPaidIn(byte[] pdf) throws IOException {
        return textWithPaidIn(pdf, "");
    }

    public static String textWithPaidIn(byte[] pdf, String password) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf, password == null ? "" : password)) {
            PDFTextStripper stripper = new PDFTextStripper() {
                // Centres of the column headings, taken from the latest heading line.
                private float out = -1, in = -1, balance = -1, paidX, paidY = -1;

                /** A chunk may hold several words, so split it where the spaces are. */
                @Override
                protected void writeString(String chunk, List<TextPosition> at) throws IOException {
                    StringBuilder word = new StringBuilder();
                    float start = 0, end = 0;
                    for (TextPosition p : at) {
                        if (p.getUnicode().isBlank()) {
                            endWord(word, start, end, at.get(0).getYDirAdj());
                            super.writeString(p.getUnicode());
                            continue;
                        }
                        if (word.isEmpty()) start = p.getXDirAdj();
                        end = p.getXDirAdj() + p.getWidthDirAdj();
                        word.append(p.getUnicode());
                    }
                    endWord(word, start, end, at.get(0).getYDirAdj());
                }

                private void endWord(StringBuilder text, float start, float end, float y) throws IOException {
                    if (text.isEmpty()) return;
                    String w = text.toString();
                    text.setLength(0);
                    if (w.equals("Paid")) {
                        paidX = start;
                        paidY = y;
                    }
                    if (w.endsWith("out") && Math.abs(y - paidY) < 3) out = (paidX + end) / 2;
                    if (w.endsWith("in") && Math.abs(y - paidY) < 3) in = (paidX + end) / 2;
                    if (w.endsWith("Balance") && Math.abs(y - paidY) < 3) balance = (start + end) / 2;
                    super.writeString(w);
                    float centre = (start + end) / 2;
                    if (out >= 0 && in > out && balance > in && w.matches("[\\d,]+\\.\\d\\d")
                            && centre > (out + in) / 2 && centre < (in + balance) / 2)
                        super.writeString(PAID_IN);
                }
            };
            stripper.setSortByPosition(true);
            return stripper.getText(document);
        }
    }

    /** Letters become x or X and digits become 9, so only the shape of each line is left. */
    public static String mask(String text) {
        return WORD.matcher(text.replaceAll("\\p{N}", "9")).replaceAll(m -> {
            String word = m.group();
            if (KEEP.contains(word.toLowerCase(Locale.UK))) return word;
            return word.replaceAll("\\p{Lu}", "X").replaceAll("[^X]", "x");
        });
    }

    /** Prints the layout, or writes it to [out] when given (the password prompt still shows on screen). */
    public static void printLayout(Path file, Path out) throws IOException {
        if (!Files.isRegularFile(file)) {
            System.out.println("File not found: " + file);
            return;
        }
        try (var in = Files.newInputStream(file)) {
            // The marker may follow a few stray bytes, so look at the first kilobyte.
            if (!new String(in.readNBytes(1024), StandardCharsets.ISO_8859_1).contains("%PDF-")) {
                System.out.println("This file is empty or is not a PDF (" + Files.size(file)
                        + " bytes). Download it again.");
                return;
            }
        }
        String text;
        try {
            text = text(file, "");
        } catch (InvalidPasswordException e) {
            Console console = System.console();
            if (console == null) throw new IOException("This PDF needs a password. Run it in a terminal.");
            char[] password = console.readPassword("PDF password (not shown, not saved): ");
            if (password == null) return;
            try {
                text = text(file, new String(password));
            } finally {
                Arrays.fill(password, '\0');
            }
        }
        String layout = text.isBlank() ? "No text found. This PDF may be a scanned image." : mask(text);
        if (out == null) System.out.println(layout);
        else {
            Files.writeString(out, layout, StandardCharsets.UTF_8);
            System.out.println("Layout written to " + out.toAbsolutePath() + " (every name and number hidden).");
        }
    }
}
