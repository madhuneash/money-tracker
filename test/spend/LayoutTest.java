package spend;

import spend.money.*;
import spend.statements.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

/** Statements from banks the app has no reader for. Every name and figure here is invented. */
public final class LayoutTest {
    private static int checks;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);

    private static void eq(Object expected, Object actual, String what) {
        checks++;
        if (!Objects.equals(expected, actual)) throw new AssertionError(what + ": expected " + expected + " but was " + actual);
    }

    private static AnyStatement.Found read(String text) {
        return AnyStatement.read(PdfWords.laidOut(text), null, TODAY);
    }

    private static String rows(AnyStatement.Found f) {
        return String.join("; ", f.rows().stream().map(r -> r.date() + " " + r.description() + " " + r.pence()).toList());
    }

    /** One line saying all that was read, or why nothing was; the phone's AnyStatementTest writes the same. */
    static String answer(String text) {
        try {
            AnyStatement.Found f = read(text);
            return f.key() + " | " + f.suggestedAccount() + " | " + f.country().code + " | " + f.opening() + " to " + f.closing() + " | " + rows(f);
        } catch (IllegalArgumentException e) {
            return "refused: " + e.getMessage();
        }
    }

    private static String bill(Map<String, Object> b) {
        StringBuilder s = new StringBuilder("shop " + b.get("shop") + " | date " + b.get("date") + " | total " + b.get("total")
                + (b.get("gift").equals(0L) ? "" : " | gift " + b.get("gift")));
        for (Object o : (List<?>) b.get("items")) {
            Map<?, ?> i = (Map<?, ?>) o;
            s.append(" | ").append(i.get("quantity")).append(" x ").append(i.get("name")).append(' ').append(i.get("pence"));
        }
        return s.toString();
    }

    /** The laid-out text as a real PDF: Courier at ten points is six points a character. */
    static byte[] pdf(String text, String password) throws java.io.IOException {
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var bytes = new java.io.ByteArrayOutputStream()) {
            var font = new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.COURIER);
            for (String sheet : text.split("\f")) {
                var page = new org.apache.pdfbox.pdmodel.PDPage(new org.apache.pdfbox.pdmodel.common.PDRectangle(900, 800));
                document.addPage(page);
                try (var content = new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                    float y = 760;
                    for (String line : sheet.split("\r?\n")) {
                        y -= 14;
                        if (line.isBlank()) continue;
                        content.beginText();
                        content.setFont(font, 10);
                        content.newLineAtOffset(20, y);
                        content.showText(line);
                        content.endText();
                    }
                }
            }
            if (password != null) document.protect(new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(password, password,
                    new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static String refused(Runnable r) {
        try {
            r.run();
            return "accepted";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** Money out, money in and balance columns, a page break, and a description on two lines. */
    static final String COLUMNS = """
            Madeup Building Society                      www.madeupsociety.co.uk
            A PERSON                                     Statement period 1 November 2026 to 30 November 2026
            Date         Description                     Money out    Money in     Balance
            1 Nov 2026   Opening balance                                            100.00
            2 Nov 2026   CORNER SHOP                         12.50                   87.50
                         LONDON
            3 Nov 2026   SALARY EXAMPLE LTD                             1,000.00   1,087.50
            \fMadeup Building Society                      www.madeupsociety.co.uk
            Date         Description                     Money out    Money in     Balance
            9 Nov 2026   REFUND FROM www.someshop.com                       5.25   1,092.75
            30 Nov 2026  RENT                               800.00                  292.75
            30 Nov 2026  Closing balance                                            292.75
            """;

    /** One amount column with minus signs, newest first, and only totals to check with. */
    static final String NEWEST_FIRST = """
            Starling Bank                                 starlingbank.com
            Money in      £50.00
            Money out     £31.00
            Date         Transaction            Amount      Balance
            05/11/2026   BOOKS                  -£20.00     £119.00
            04/11/2026   FROM A FRIEND          +£50.00     £139.00
            02/11/2026   TEA                    -£11.00      £89.00
            """;

    /** A credit card: years left out, payments marked CR, no running balance. */
    static final String CARD = """
            Example Card Company                    Statement date 15 January 2026
            Credit limit £3,000.00                  Minimum payment £25.00
            Previous balance        £200.00
            New balance             £80.49
            Transaction date   Details                      Amount
            28 Dec             TRAIN TICKETS                 45.50
            2 Jan              PAYMENT THANK YOU            200.00 CR
            9 Jan              GROCER                        34.99
            """;

    /** Amounts without any sign: the balance says which way each went. Several payments under one date. */
    static final String UNSIGNED = """
            State Bank of India            IFSC SBIN0000000
            Opening Balance   Total Debits   Total Credits   Closing Balance
                  1,000.00         350.00        2,000.00          2,650.00
            Txn Date      Narration                  Amount        Balance
            01-Nov-26     UPI/EXAMPLE STORE          100.00         900.00
                          UPI/EXAMPLE CAFE           250.00         650.00
            04-Nov-26     NEFT EXAMPLE EMPLOYER    2,000.00       2,650.00
            """;

    static final String HDFC = """
            Page No .: 1                                                HDFC Bank      www.hdfcbank.com
            From : 01/11/2026     To : 30/11/2026                       Statement of account
            Date       Narration                          Chq./Ref.No.       Value Dt    Withdrawal Amt.  Deposit Amt.  Closing Balance
            01/11/26   NEFT CR-MADE0000001-MADEUP EMPL    MADE260000000001   01/11/26                        50,000.00        51,000.00
                       LTD-SALARY NOV
            03/11/26   UPI-EXAMPLE FOOD-ORDER             0000000000000001   03/11/26             450.00                      50,550.00
            30/11/26   INTEREST PAID TILL 30-NOV-2026     0000000000000005   30/11/26                           212.00        50,762.00
            STATEMENT SUMMARY :-
            Opening Balance   Dr Count   Cr Count        Debits       Credits   Closing Bal
                   1,000.00          1          2        450.00     50,212.00     50,762.00
            """;

    static final String MONZO = """
            Monzo current account                          monzo.com
            Total outgoings   -£15.00      Total deposits   +£40.00
            Date         Description                      (GBP) Amount   (GBP) Balance
            06/11/2026   EXAMPLE BAKERY                          -5.00          125.00
            05/11/2026   A Friend                                40.00          130.00
            02/11/2026   EXAMPLE BUS                            -10.00           90.00
            """;

    static final String HSBC_CARD = """
            HSBC UK credit card            Credit limit £1,000.00
            Previous Balance      £50.00
            New Balance           £62.30
            Received by us   Transaction date   Details                       Amount
            03 Nov 26        02 Nov 26          EXAMPLE SHOP                   62.30
            10 Nov 26        10 Nov 26          PAYMENT - THANK YOU            50.00CR
            """;

    public static void main(String[] args) throws Exception {
        AnyStatement.Found f = read(COLUMNS);
        eq("2026-11-02 CORNER SHOP LONDON -1250; 2026-11-03 SALARY EXAMPLE LTD 100000; 2026-11-09 REFUND FROM www.someshop.com 525; "
                + "2026-11-30 RENT -80000", rows(f), "columns");
        eq("10000 29275 madeupsociety|date,description,money out,money in,balance", f.opening() + " " + f.closing() + " " + f.key(), "its ends and key");
        eq("Madeupsociety", f.suggestedAccount(), "account from the web address");

        f = read(NEWEST_FIRST);
        eq("2026-11-02 TEA -1100; 2026-11-04 FROM A FRIEND 5000; 2026-11-05 BOOKS -2000", rows(f), "newest first");
        eq("Starling 10000", f.suggestedAccount() + " " + f.opening(), "bank by name");

        f = read(CARD);
        eq("2025-12-28 TRAIN TICKETS -4550; 2026-01-02 PAYMENT THANK YOU 20000; 2026-01-09 GROCER -3499", rows(f), "a card, over the new year");
        eq("true -20000 -8049", f.card() + " " + f.opening() + " " + f.closing(), "what is owed is negative");

        f = read(UNSIGNED);
        eq("2026-11-01 UPI-EXAMPLE STORE -10000; 2026-11-01 UPI-EXAMPLE CAFE -25000; 2026-11-04 NEFT EXAMPLE EMPLOYER 200000", rows(f), "no signs");
        eq(Country.INDIA, f.country(), "rupees");

        // The same layout next month has the same key, even in a month with no money in.
        eq(read(COLUMNS).key(), read(COLUMNS.replace("SALARY EXAMPLE LTD                             1,000.00   1,087.50",
                "BUS                                 1.00                  86.50").replace("REFUND FROM www.someshop.com                       5.25   1,092.75",
                "TRAM                                1.00                  85.50").replace("800.00                  292.75", " 80.00                    5.50")
                .replace("Closing balance                                            292.75", "Closing balance                                              5.50")).key(),
                "key does not depend on the payments");

        // Every single figure matters: change any one and nothing is read.
        String wrong = "The payments read do not add up to the balances on this statement, so nothing was imported.";
        eq(wrong, refused(() -> read(COLUMNS.replace("800.00 ", "801.00 "))), "a changed payment");
        eq(wrong, refused(() -> read(COLUMNS.replace("1,087.50", "1,087.51"))), "a changed balance");
        eq(wrong, refused(() -> read(CARD.replace("34.99", "43.99"))), "a changed card payment");
        eq(wrong, refused(() -> read(COLUMNS.replaceFirst("(?m)^30 Nov 2026  RENT.*\\n", ""))), "a missing last row");

        // Other documents are not statements.
        String invoice = """
                Example Traders Ltd            Invoice
                Invoice date 3 November 2026
                Description            Qty     Price     Amount
                Desk lamp               1      20.00      20.00
                Total                                     20.00
                """;
        eq(true, refused(() -> read(invoice)).startsWith("This does not look like a bank statement"), "an invoice");
        eq(true, refused(() -> read("Dear reader,\nthis is a letter dated 3 November 2026.\n")).startsWith("This does not look like"), "a letter");
        eq("No text found. This PDF may be a scanned image.", refused(() -> read("")), "a scan");
        String payslip = """
                Example Employer          Payslip
                Pay date      Details             Amount
                30/11/2026    Basic pay         2,000.00
                30/11/2026    Income tax          300.00
                Net pay                         1,700.00
                """;
        eq(false, refused(() -> read(payslip)).equals("accepted"), "a payslip");

        // Without printed balances the person types them, and they are still checked.
        String bare = NEWEST_FIRST.replaceAll("(?m)^Money.*\\n", "");
        try {
            read(bare);
            throw new AssertionError("needs balances");
        } catch (AnyStatement.NeedsBalances e) {
            eq(3, e.rows, "rows waiting for a proof");
        }
        eq(3, AnyStatement.read(PdfWords.laidOut(bare), new long[] {10000, 11900}, TODAY).rows().size(), "typed balances");
        eq(wrong, refused(() -> AnyStatement.read(PdfWords.laidOut(bare), new long[] {10000, 11901}, TODAY)), "typed wrongly");

        // The app's own readers and this one agree on every date and amount of a layout they both know.
        Map<String, java.util.function.Function<String, List<Csv.Row>>> own = new LinkedHashMap<>();
        own.put(HDFC, HdfcStatement::parse);
        own.put(MONZO, MonzoStatement::parse);
        own.put(HSBC_CARD, HsbcCard::parse);
        for (var e : own.entrySet())
            eq(e.getValue().apply(e.getKey().replaceAll(" {2,}", " ")).stream().map(r -> r.date() + " " + r.pence()).sorted().toList(),
                    read(e.getKey()).rows().stream().map(r -> r.date() + " " + r.pence()).sorted().toList(), "agrees with " + e.getKey().lines().findFirst().orElse(""));
        // The phone reads the same file to the same answers.
        for (String part : Files.readString(Path.of("test/fixtures/any-statements.txt")).split("(?m)^== ")) {
            if (part.isBlank()) continue;
            String[] lines = part.split("\\r?\\n", 3);
            eq(lines[1], answer(lines[2]), lines[0]);
        }
        // Bills in PDF form; the phone reads the same file to the same answers.
        for (String part : Files.readString(Path.of("test/fixtures/pdf-bills.txt")).split("(?m)^== ")) {
            if (part.isBlank()) continue;
            String[] lines = part.split("\\r?\\n", 3);
            eq(lines[1], String.join(" || ", spend.bills.Invoice.bills(PdfWords.laidOut(lines[2]), TODAY).stream().map(LayoutTest::bill).toList()), lines[0]);
        }
        // Till receipts and e-mailed ones: whose they are, and a name printed under its product code.
        for (String part : Files.readString(Path.of("test/fixtures/till-bills.txt")).split("(?m)^== ")) {
            if (part.isBlank()) continue;
            String[] lines = part.split("\\r?\\n", 3);
            eq(lines[1], bill(spend.bills.Bill.fromText(lines[2])), lines[0]);
        }
        eq(true, refused(() -> spend.bills.Invoice.read(List.of(), TODAY)).startsWith("No text found"), "a scanned bill");
        // A gift card taken off before the grand total: the bill is what both came to.
        String gift = "Order placed 12 February 2026\nItem(s) Subtotal:      £20.00\nPostage & Packing:     £0.00\nTotal:                 £20.00\n"
                + "Gift Card:            -£%s\nGrand Total:           £%s\nDelivered 14 February\nExample Kettle\n£20.00\nwww.amazon.co.uk";
        for (String[] c : new String[][] {{"20.00", "0.00", "2000 gift 0"}, {"5.00", "15.00", "2000  500"}}) {
            var b = spend.bills.Invoice.read(PdfWords.laidOut(gift.formatted(c[0], c[1])), TODAY);
            eq(c[2] + " [Example Kettle]", b.get("total") + " " + b.get("tender") + " " + b.get("gift") + " "
                    + ((List<?>) b.get("items")).stream().map(i -> ((java.util.Map<?, ?>) i).get("name")).toList(), "gift card of £" + c[0]);
        }
        // Words read from a picture: £ taken for E, 1 for l, 0 for o, and a price split in two.
        var boxes = new ArrayList<PdfWords.Box>();
        String[][] seen = {{"40", "10", "Example"}, {"130", "12", "Lamp"}, {"800", "9", "El"}, {"826", "11", "2.99"}, {"40", "50", "Example"}, {"130", "50", "Mug"}, {"800", "52", "E69.oo"}, {"1000", "50", "end"}};
        for (String[] b : seen) boxes.add(new PdfWords.Box(Integer.parseInt(b[0]), Integer.parseInt(b[0]) + b[2].length() * 11, Integer.parseInt(b[1]), Integer.parseInt(b[1]) + 20, b[2]));
        // An order beside its summary, photographed at an angle: the order date, the product, and how it was paid.
        List<PdfWords.Box> photo = Files.readAllLines(Path.of("test/fixtures/photo-of-order.txt")).stream().map(l -> l.split("\t"))
                .map(p -> new PdfWords.Box(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), p[4])).toList();
        var order = spend.bills.Invoice.photo(photo, LocalDate.of(2026, 12, 1));
        eq("Argos 2026-11-03 149999 50000 [{name=Example Gaming Laptop 16in 1TB, quantity=1, pence=149999, saved=0}]",
                order.get("shop") + " " + order.get("date") + " " + order.get("total") + " " + order.get("gift") + " " + order.get("items"), "a photo of an order page");
        // Taken at an angle, so its lines slope one way at the top and the other at the foot; the weekday tells the year.
        var angled = spend.bills.Invoice.photo(Files.readAllLines(Path.of("test/fixtures/photo-at-an-angle.txt")).stream().map(l -> l.split("\t"))
                .map(p -> new PdfWords.Box(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), p[4])).toList(), LocalDate.of(2026, 12, 1));
        eq("Argos 2025-11-13 61500 55000 Example Lamp Base with Shade - Clear 2500, Example Oven 5L 1200W Kitchen - Blue 55000, Example Stepladder Set - 20cm 4000",
                angled.get("shop") + " " + angled.get("date") + " " + angled.get("total") + " " + angled.get("gift") + " " + String.join(", ", ((List<?>) angled.get("items")).stream()
                        .map(i -> ((java.util.Map<?, ?>) i).get("name") + " " + ((java.util.Map<?, ?>) i).get("pence")).toList()), "a photo taken at an angle");
        eq(List.of("Example Lamp £12.99", "Example Mug £69.00 end"), PdfWords.placed(boxes).stream().map(PdfWords.Row::text).toList(), "misread prices repaired");
        // Nothing found but the postage: no made-up item, so the bill waits to be checked.
        eq("[]", String.valueOf(spend.bills.Invoice.read(PdfWords.laidOut("Order placed 12 February 2026\nPostage & Packing:   £3.00\nGrand Total:   £12.00"), TODAY).get("items")), "postage alone is no item");
        // Real PDF files give the same answers as the laid-out text.
        eq(rows(read(COLUMNS)), rows(AnyStatement.read(PdfWords.read(pdf(COLUMNS, null), ""), null, TODAY)), "as a PDF");
        eq(rows(read(CARD)), rows(AnyStatement.read(PdfWords.read(pdf(CARD, "example-pass"), "example-pass"), null, TODAY)), "as a locked PDF");
        // A date that does not exist is no date, and a year far off is a mistake: neither may quietly become a payment.
        for (String no : List.of("31/02/2026", "2026-02-30", "29 Feb 2026", "31-Apr-2026")) eq(null, Csv.date(no), no + " does not exist");
        eq(LocalDate.of(2024, 2, 29), Csv.date("29/02/24"), "a leap day does");
        eq("Row 2: unrecognised date.", refused(() -> Csv.parse("01/02/2026,A,-1.00\n31/02/2026,B,-1.00\n01/03/2026,C,-1.00\n", false)), "refused by its row");
        for (String day : List.of("01/03/1900", "01/03/2099"))
            eq("Row 2: the year in " + day + " looks wrong.", refused(() -> Csv.parse("01/02/2026,A,-1.00\n" + day + ",B,-1.00\n", false)), "an unlikely year");
        eq(1, Csv.parse(LocalDate.now().plusDays(3) + ",PENDING,-1.00\n", false).size(), "a payment about to be taken is kept");
        // A small PDF that unpacks to a third of a gigabyte is turned away at once.
        var packed = new java.io.ByteArrayOutputStream();
        packed.writeBytes("%PDF-1.4\n1 0 obj\n<</Filter/FlateDecode>>\nstream\n".getBytes());
        try (var out = new java.util.zip.DeflaterOutputStream(packed, new java.util.zip.Deflater(1))) {
            for (int i = 0; i < 320; i++) out.write(new byte[1 << 20]);
        }
        long began = System.nanoTime();
        eq("This PDF unpacks to far more than a statement or a bill holds, so it was not read.", refused(() -> PdfWords.read(packed.toByteArray(), "")), "a PDF bomb");
        eq(true, System.nanoTime() - began < 5_000_000_000L, "and quickly");
        System.out.println("LayoutTest: all " + checks + " checks passed.");
    }
}
