package spend;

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

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ContractTest");
        List<String> actual = lines(Files.readString(CSV));
        if (args.length > 0 && args[0].equals("--write")) {
            Files.write(EXPECTED, actual);
            System.out.println("Wrote " + EXPECTED);
            return;
        }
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

    /** id | date | pence | masked description | category, as the laptop stores each row. */
    static List<String> lines(String csv) {
        List<Csv.Row> rows = Csv.parse(csv, false);
        List<String> ids = Store.idsFor("Monzo", rows);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Csv.Row r = rows.get(i);
            String id = ids.get(i), description = Store.mask(r.description());
            out.add(String.join(" | ", id, r.date().toString(), Long.toString(r.pence()), description,
                    Categories.categorise(description, r.pence(), Map.of())));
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
