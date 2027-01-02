package spend;

import spend.money.*;
import spend.statements.*;
import spend.bills.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The laptop and phone must read the same statement the same way, or syncing would count payments twice
 * or file them differently. Both apps check themselves against test/fixtures/shared-expected.txt; the
 * phone's copy of this check is SharedFixtureTest. Run with --write to rebuild the expected file after a
 * deliberate change to reading or categories (then look at the difference before keeping it).
 */
public class ContractTest {
    static final Path CSV = Path.of("test/fixtures/shared.csv");
    static final Path EXPECTED = Path.of("test/fixtures/shared-expected.txt");
    /** A made-up Indian bank export, read with the India rules. */
    static final Path INDIA_CSV = Path.of("test/fixtures/shared-india.csv");
    static final Path INDIA_EXPECTED = Path.of("test/fixtures/shared-india-expected.txt");
    /** Made-up HDFC (monthly and yearly) and CUB statements, as text from their PDFs, with the expected rows. */
    static final Path HDFC = Path.of("test/fixtures/hdfc-statement.txt");
    static final Path HDFC_EXPECTED = Path.of("test/fixtures/hdfc-statement-expected.txt");
    static final Path HDFC_YEARLY = Path.of("test/fixtures/hdfc-yearly-statement.txt");
    static final Path HDFC_YEARLY_EXPECTED = Path.of("test/fixtures/hdfc-yearly-statement-expected.txt");
    static final Path CUB = Path.of("test/fixtures/cub-statement.txt");
    static final Path CUB_EXPECTED = Path.of("test/fixtures/cub-statement-expected.txt");

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ContractTest");
        List<String> actual = lines(Files.readString(CSV));
        List<String> india = lines(Files.readString(INDIA_CSV), "HDFC savings", Country.INDIA);
        List<String> hdfc = lines(HdfcStatement.parse(Files.readString(HDFC)), "HDFC savings", Country.INDIA);
        List<String> hdfcYearly = lines(HdfcYearlyStatement.parse(Files.readString(HDFC_YEARLY)), "HDFC savings", Country.INDIA);
        List<String> cub = lines(CubStatement.parse(Files.readString(CUB)), "CUB savings", Country.INDIA);
        if (args.length > 0 && args[0].equals("--write")) {
            write(EXPECTED, actual);
            write(INDIA_EXPECTED, india);
            write(HDFC_EXPECTED, hdfc);
            write(CUB_EXPECTED, cub);
            write(HDFC_YEARLY_EXPECTED, hdfcYearly);
            System.out.println("Wrote " + EXPECTED + ", " + INDIA_EXPECTED + ", " + HDFC_EXPECTED + ", " + HDFC_YEARLY_EXPECTED + " and " + CUB_EXPECTED);
            return;
        }
        same(t, HDFC_EXPECTED, hdfc, "HDFC statement");
        same(t, CUB_EXPECTED, cub, "CUB statement");
        same(t, HDFC_YEARLY_EXPECTED, hdfcYearly, "HDFC yearly statement");
        List<String> indiaWanted = Files.readAllLines(INDIA_EXPECTED);
        t.eq(indiaWanted.size(), india.size(), "India row count");
        for (int i = 0; i < Math.min(indiaWanted.size(), india.size()); i++)
            t.eq(indiaWanted.get(i), india.get(i), "India row " + (i + 1));
        trips(t);
        categories(t);
        giftBack(t);
        refunds(t);
        // A curled bill photo, as read: prices up to half a row above or below their names.
        List<String> bill = curledBill(Files.readAllLines(Path.of("test/fixtures/curled-bill.tsv")));
        List<String> wanted = Files.readAllLines(Path.of("test/fixtures/curled-bill-expected.txt"));
        t.eq(wanted.size(), bill.size(), "curled bill: lines");
        for (int i = 0; i < Math.min(wanted.size(), bill.size()); i++) t.eq(wanted.get(i), bill.get(i), "curled bill line " + (i + 1));

        List<String> expected = Files.readAllLines(EXPECTED);
        t.eq(expected.size(), actual.size(), "row count");
        for (int i = 0; i < Math.min(expected.size(), actual.size()); i++)
            t.eq(expected.get(i), actual.get(i), "row " + (i + 1));
        System.exit(t.finish());
    }

    /** The built-in categories. The phone's copy is CategoryRulesTest. */
    static void categories(TestKit t) throws Exception {
        for (String line : Files.readAllLines(Path.of("test/fixtures/categories.txt"))) {
            if (line.startsWith("#")) continue;
            String[] f = line.split("\\|");
            t.eq(f[3], spend.money.Categories.categorise(spend.money.Country.of(f[0]), f[2], Long.parseLong(f[1]), java.util.Map.of()), line);
        }
    }

    /** Which money received paid for a gift card. The phone's copy is GiftBackTest. */
    static void giftBack(TestKit t) throws Exception {
        for (String line : Files.readAllLines(Path.of("test/fixtures/gift-back.txt"))) {
            if (line.startsWith("#")) continue;
            String[] f = line.split("\\|", -1);
            List<spend.money.GiftBack.Card> cards = java.util.Arrays.stream(f[1].split(",")).map(c -> c.split(" "))
                    .map(c -> new spend.money.GiftBack.Card(c[0], java.time.LocalDate.parse(c[1]), Long.parseLong(c[2]))).toList();
            List<spend.money.GiftBack.In> in = java.util.Arrays.stream(f[2].split(",")).map(c -> c.split(" "))
                    .map(c -> new spend.money.GiftBack.In(c[0], java.time.LocalDate.parse(c[1]), Long.parseLong(c[2]))).toList();
            t.eq(f[3], f[0].equals("likely")
                    ? String.join(" ", spend.money.GiftBack.likely(cards, in).entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList())
                    : String.join(" ", spend.money.GiftBack.options(cards.getFirst(), in).stream().map(spend.money.GiftBack.In::id).toList()), line);
        }
    }

    /** Which money received gave back which payment. The phone's copy is RefundsTest. */
    static void refunds(TestKit t) throws Exception {
        for (String line : Files.readAllLines(Path.of("test/fixtures/refunds.txt"))) {
            if (line.startsWith("#")) continue;
            String[] f = line.split("\\|", -1);
            List<spend.money.Refunds.Pay> all = java.util.Arrays.stream(f[1].split(";")).map(p -> p.split(",", 5))
                    .map(p -> new spend.money.Refunds.Pay(p[0].replace("!", ""), java.time.LocalDate.parse(p[1]), Long.parseLong(p[2]), p[3], p[4], !p[0].startsWith("!"))).toList();
            java.util.Map<String, String> said = new java.util.HashMap<>();
            for (String c : f[2].split(",")) if (!c.isEmpty()) said.put(c.substring(0, c.indexOf('=')), c.substring(c.indexOf('=') + 1));
            var links = spend.money.Refunds.links(all, said);
            t.eq(f[f.length - 1], f[0].equals("links")
                    ? String.join(" ", links.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().payment() + ":" + e.getValue().pence()).sorted().toList())
                    : String.join(" ", spend.money.Refunds.options(all.stream().filter(p -> p.id().equals(f[3])).findFirst().orElseThrow(), all, links).stream()
                            .map(spend.money.Refunds.Pay::id).toList()), line);
        }
    }

    /** Which payments are abroad and what they were for. The phone's copy is TripsTest. */
    static void trips(TestKit t) throws Exception {
        for (String line : Files.readAllLines(Path.of("test/fixtures/trips.txt"))) {
            if (line.startsWith("#")) continue;
            String[] f = line.split("\\|", -1);
            switch (f[0]) {
                case "guess" -> t.eq(f[3], Trips.guess(f[1], f[2]), line);
                case "abroad" -> {
                    Trips.Money m = Trips.foreignIn(f[2], Country.UK);
                    t.eq(f[3] + " " + f[4], (Trips.abroad(f[1], f[2], Country.UK) ? "yes " : "no ") + (m == null ? "-" : m.currency() + " " + m.amount()), line);
                }
                default -> t.eq(f[3], String.join(" ", Trips.parts(f[1], Long.parseLong(f[2])).entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList()), line);
            }
        }
    }

    /** id | date | pence | masked description | category, as the laptop stores each row. */
    static List<String> lines(String csv) {
        return lines(csv, "Monzo", Country.UK);
    }

    static List<String> lines(String csv, String account, Country country) {
        return lines(Csv.parse(csv, false), account, country);
    }

    /** Written with LF line endings on every system, as the files are kept in the repository. */
    static void write(Path file, List<String> lines) throws Exception {
        Files.writeString(file, String.join("\n", lines) + "\n");
    }

    static void same(TestKit t, Path expectedFile, List<String> actual, String what) throws Exception {
        List<String> wanted = Files.readAllLines(expectedFile);
        t.eq(wanted.size(), actual.size(), what + ": row count");
        for (int i = 0; i < Math.min(wanted.size(), actual.size()); i++) t.eq(wanted.get(i), actual.get(i), what + " row " + (i + 1));
    }

    static List<String> lines(List<Csv.Row> rows, String account, Country country) {
        List<String> ids = Store.idsFor(account, rows);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Csv.Row r = rows.get(i);
            String id = ids.get(i), description = Store.mask(r.description());
            out.add(String.join(" | ", id, r.date().toString(), Long.toString(r.pence()), description,
                    Categories.categorise(country, description, r.pence(), Map.of())));
        }
        return out;
    }
    /** The bill as the laptop reads it: shop | date | total | tender, then name | quantity | pence | saved. */
    @SuppressWarnings("unchecked")
    static List<String> curledBill(List<String> tsv) {
        List<Screenshot.Line> lines = new ArrayList<>();
        for (String l : tsv) {
            String[] f = l.split("\t", 3);
            if (f.length == 3) lines.add(new Screenshot.Line(Integer.parseInt(f[0]), Integer.parseInt(f[1]), f[2]));
        }
        Map<String, Object> bill = Bill.parse(Bill.level(lines));
        List<String> out = new ArrayList<>();
        out.add(bill.get("shop") + " | " + bill.get("date") + " | " + bill.get("total") + " | " + bill.get("tender"));
        for (Map<String, Object> i : (List<Map<String, Object>>) bill.get("items"))
            out.add(i.get("name") + " | " + i.get("quantity") + " | " + i.get("pence") + " | " + i.get("saved"));
        return out;
    }
}
