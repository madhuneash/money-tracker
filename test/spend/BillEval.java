package spend;

import spend.bills.*;
import spend.statements.PdfWords;

import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

/**
 * Scores how well bills are read, field by field, so two versions of the reader can be compared. A test says
 * pass or fail; this says how often.
 * <ul>
 * <li>clean: the invented bills in test/fixtures.</li>
 * <li>smudged: the same bills with the mistakes a text reader makes (0 for O, a lost point, a missing line), always the same ones.</li>
 * <li>photos: openly licensed receipt photos, if evals/get_receipts.py has fetched them. Windows only.</li>
 * </ul>
 * "quietly_wrong" matters most, and lower is better: bills that looked complete, so would be saved without a
 * question, with a wrong shop, date or total.
 * Usage: BillEval results.json [folder of photos]
 */
public final class BillEval {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
    private static final int COPIES = 8;

    record Item(String name, long pence) {}
    record Want(String shop, String date, long total, List<Item> items) {}

    /** Counts for one set of bills. */
    private static final class Score {
        int bills, shop, date, total, quiet;
        double items;
        int withItems;

        synchronized void add(Want w, Map<String, Object> got) {
            bills++;
            boolean s = got != null && sameShop(w.shop, String.valueOf(got.get("shop"))), d = got != null && w.date.equals(got.get("date")),
                    t = got != null && ((Number) got.get("total")).longValue() == w.total;
            if (s) shop++;
            if (d) date++;
            if (t) total++;
            List<Item> read = got == null ? List.of() : ((List<?>) got.get("items")).stream().map(o -> (Map<?, ?>) o)
                    .map(i -> new Item(String.valueOf(i.get("name")), ((Number) i.get("pence")).longValue())).toList();
            if (w.items != null) {
                withItems++;
                items += f1(w.items, read);
            }
            if (got != null && !(s && d && t) && !"".equals(got.get("shop")) && !"".equals(got.get("date")) && !read.isEmpty()
                    && read.stream().mapToLong(Item::pence).sum() == ((Number) got.get("total")).longValue()) quiet++;
        }

        void into(Map<String, Object> out, String set) {
            System.out.printf(Locale.UK, "%-8s %4d bills   shop %5.1f%%   date %5.1f%%   total %5.1f%%   items %s   quietly wrong %4.1f%%%n", set, bills,
                    pc(shop), pc(date), pc(total), withItems == 0 ? "    -" : String.format(Locale.UK, "%5.1f%%", 100 * items / withItems), pc(quiet));
            String p = "bills." + set + ".";
            out.put(p + "shop", round(pc(shop)));
            out.put(p + "date", round(pc(date)));
            out.put(p + "total", round(pc(total)));
            if (withItems > 0) out.put(p + "items", round(100 * items / withItems));
            out.put(p + "quietly_wrong", round(pc(quiet)));
        }

        private static double round(double v) {
            return Math.round(v * 10) / 10.0;
        }

        private double pc(int n) {
            return bills == 0 ? 0 : 100.0 * n / bills;
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        Score clean = new Score(), smudged = new Score();
        for (String file : List.of("till-bills.txt", "pdf-bills.txt")) {
            int n = 0;
            for (String part : Files.readString(Path.of("test/fixtures", file)).split("(?m)^== ")) {
                if (part.isBlank()) continue;
                String[] lines = part.split("\\r?\\n", 3);
                List<Want> want = Arrays.stream(lines[1].split(" \\|\\| ")).map(BillEval::want).toList();
                boolean till = file.startsWith("till");
                score(clean, want, till, lines[2]);
                for (int copy = 0; copy < COPIES; copy++) score(smudged, want, till, smudge(lines[2], new Random(1000L * n + copy + (till ? 7 : 0))));
                n++;
            }
        }
        clean.into(out, "clean");
        smudged.into(out, "smudged");
        Path photos = args.length > 1 ? Path.of(args[1]) : null;
        if (photos != null && Files.exists(photos.resolve("answers.tsv"))) photos(photos).into(out, "photos");
        else System.out.println("photos   not scored: run  python evals/get_receipts.py  first");
        Path results = Path.of(args[0]);
        if (results.getParent() != null) Files.createDirectories(results.getParent());
        Files.writeString(results, Json.write(out));
        System.exit(0);
    }

    private static void score(Score score, List<Want> want, boolean till, String text) {
        List<Map<String, Object>> got;
        try {
            got = till ? List.of(Bill.fromText(text)) : Invoice.bills(PdfWords.laidOut(text), TODAY);
        } catch (IllegalArgumentException e) {
            got = List.of(); // refused: nothing read, and nothing wrong saved
        }
        for (int i = 0; i < want.size(); i++) score.add(want.get(i), i < got.size() ? got.get(i) : null);
    }

    private static Score photos(Path dir) throws Exception {
        Score score = new Score();
        List<String> misses = Collections.synchronizedList(new ArrayList<>());
        try (var pool = Executors.newFixedThreadPool(3)) {
            for (String line : Files.readAllLines(dir.resolve("answers.tsv"))) {
                String[] f = line.split("\t");
                pool.submit(() -> {
                    Map<String, Object> got = null;
                    try {
                        got = Bill.read(Files.readAllBytes(dir.resolve(f[0])));
                    } catch (Exception e) {
                        misses.add(f[0] + " not read: " + e.getMessage());
                    }
                    Want w = new Want(f[1], f[2], Long.parseLong(f[3]), null);
                    score.add(w, got);
                    if (got != null) misses.add(f[0] + "\twanted " + f[1] + " | " + f[2] + " | " + f[3] + "\tread " + got.get("shop") + " | " + got.get("date") + " | " + got.get("total"));
                });
            }
        }
        if (!misses.isEmpty() && misses.stream().allMatch(m -> m.contains(" not read: ")))
            throw new IllegalStateException("No photo could be read at all, so this is not a score: " + misses.getFirst());
        Collections.sort(misses);
        Files.write(dir.resolve("last-run.tsv"), misses); // beside the photos, to see what went wrong
        return score;
    }

    /** "shop X | date D | total N | 2 x Name 1998", as the fixtures write the right answer. */
    static Want want(String line) {
        String shop = "", date = "";
        long total = 0;
        List<Item> items = new ArrayList<>();
        for (String p : line.split(" \\| ")) {
            p = p.strip();
            if (p.startsWith("shop ")) shop = p.substring(5);
            else if (p.startsWith("date ")) date = p.substring(5);
            else if (p.startsWith("total ")) total = Long.parseLong(p.substring(6));
            else if (p.matches("\\d+ x .* \\d+")) items.add(new Item(p.replaceAll("^\\d+ x | \\d+$", ""), Long.parseLong(p.substring(p.lastIndexOf(' ') + 1))));
        }
        return new Want(shop, date, total, items);
    }

    /** How many of the items were found, and how many of those found are right, as one figure from 0 to 1. */
    static double f1(List<Item> want, List<Item> got) {
        List<Item> left = new ArrayList<>(got);
        int hits = 0;
        for (Item w : want)
            for (Item g : left)
                if (g.pence == w.pence && close(letters(w.name), letters(g.name), 0.75)) {
                    left.remove(g);
                    hits++;
                    break;
                }
        return want.isEmpty() && got.isEmpty() ? 1 : 2.0 * hits / (want.size() + got.size());
    }

    /** The same shop, give or take "Ltd" and a misread letter: "ACME STORES SDN BHD" is Acme Stores. */
    static boolean sameShop(String want, String got) {
        String w = shopName(want), g = shopName(got);
        if (g.isEmpty()) return w.isEmpty();
        return w.equals(g) || close(w, g, 0.8) || Math.min(w.length(), g.length()) >= 4 && (w.contains(g) || g.contains(w));
    }

    private static String shopName(String s) {
        return letters(s.toLowerCase(Locale.UK).replaceAll("\\([^)]*\\)", " ").replaceAll("\\b(sdn\\.?|bhd\\.?|ltd\\.?|limited|plc|inc|pvt|llp)(?![a-z])", " "));
    }

    private static String letters(String s) {
        return s.toLowerCase(Locale.UK).replaceAll("[^a-z0-9]", "");
    }

    static boolean close(String a, String b, double least) {
        int longest = Math.max(a.length(), b.length());
        if (longest == 0) return true;
        int[] row = IntStream.rangeClosed(0, b.length()).toArray();
        for (int i = 1; i <= a.length(); i++) {
            int corner = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int best = Math.min(Math.min(row[j], row[j - 1]) + 1, corner + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                corner = row[j];
                row[j] = best;
            }
        }
        return 1 - (double) row[b.length()] / longest >= least;
    }

    private static final String FROM = "0O15S8Bl£.", TO = "O0lS5B81E,";

    /** The text as a reader might give it from a poor photo: about one character in 60 misread, and one line in 50 lost. */
    static String smudge(String text, Random r) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("(?<=\\n)")) {
            if (r.nextInt(50) == 0) continue;
            for (char c : line.toCharArray()) {
                int k = FROM.indexOf(c);
                out.append(k >= 0 && r.nextInt(15) == 0 ? TO.charAt(k) : c);
            }
        }
        return out.toString();
    }
}
