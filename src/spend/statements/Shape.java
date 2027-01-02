package spend.statements;

import spend.Json;
import spend.money.Store;
import spend.statements.PdfWords.Row;
import spend.statements.PdfWords.Word;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * How to read a kind of statement that AnyStatement cannot make out alone: where the date stands and how it is
 * written, how amounts are written, and what the bank calls its opening and closing balance. A model
 * works it out from a copy with every letter an x and every digit a 9, and only ever fills in a form: nothing
 * it says is run as code. A shape rewrites the page into words AnyStatement knows, whose proof then decides; a wrong
 * shape imports nothing. It is kept beside the data, so the next statement like it needs no model.
 */
public record Shape(int dateWord, String order, String amounts, List<String> opening, List<String> closing, List<String> skip) {
    /** Fills in {@link #FORM} from a masked page. */
    public interface Helper {
        Object ask(String system, String page, Map<String, Object> form) throws IOException;
    }

    static final List<String> ORDERS = List.of("day_month_year", "month_day_year", "year_month_day");
    static final List<String> AMOUNTS = List.of("plain", "spaces", "apostrophes", "whole");
    private static final int MOST_LABELS = 12;

    public static final String SYSTEM = """
            You work out how a bank statement is laid out. In the copy you get, every letter is x or X and every digit is 9, \
            except for a few common banking words. Each line starts with its number and a colon. Two spaces or more separate columns.
            A payment line holds a date, a description and one or more amounts. Fill in the form:
            date_word: how many words stand before the date on a payment line (0 when the date is first, 1 after a row number).
            date_order: the order the date is written in. Use the hint about its parts.
            amounts: "plain" for 9,999.99 or 9.999,99; "spaces" for 9 999,99; "apostrophes" for 9'999.99; "whole" for amounts with no decimals.
            opening_lines: numbers of up to 3 lines that may state the balance before the first payment, likeliest first.
            closing_lines: numbers of up to 3 lines that may state the balance after the last payment, likeliest first.
            not_payment_lines: numbers of lines among the payments that state a total or a balance and are not payments.
            Use an empty list where there is none. Most statements state both balances above or below the payments.""";

    public static final Map<String, Object> FORM = Store.map("type", "object", "additionalProperties", false,
            "properties", Store.map("date_word", Map.of("type", "integer"), "date_order", Map.of("type", "string", "enum", ORDERS),
                    "amounts", Map.of("type", "string", "enum", AMOUNTS), "opening_lines", lines(), "closing_lines", lines(), "not_payment_lines", lines()),
            "required", List.of("date_word", "date_order", "amounts", "opening_lines", "closing_lines", "not_payment_lines"));

    private static Map<String, Object> lines() {
        return Map.of("type", "array", "items", Map.of("type", "integer"));
    }

    // ------------------------------------------------------------------ asking

    /** Whether the page has enough dated lines with figures to be worth asking about. */
    static boolean likely(List<Row> page) {
        return page.stream().filter(r -> dated(r) >= 0 && r.words().stream().filter(w -> w.text().matches(".*\\d.*")).count() >= 2).limit(3).count() == 3;
    }

    /** Where a line's date is, in any order, within its first few words; or -1. */
    private static int dated(Row r) {
        for (int i = 0; i < Math.min(5, r.words().size()); i++)
            for (String order : ORDERS) if (date(r.words(), i, order) != null) return i;
        return -1;
    }

    /** The page with every letter and digit hidden: all a model is shown. */
    static String masked(List<Row> page) {
        StringBuilder out = new StringBuilder();
        int[] most = new int[3];
        for (int i = 0; i < page.size(); i++) {
            Row row = page.get(i);
            int at = dated(row);
            if (at >= 0) {
                Matcher m = PARTS.matcher(row.words().get(at).text());
                if (m.matches()) for (int p = 0; p < 3; p++) if (m.group(p + 1) != null) most[p] = Math.max(most[p], Integer.parseInt(m.group(p + 1)));
            }
            if (i >= 70 && i < page.size() - 15) continue;
            StringBuilder line = new StringBuilder();
            double end = Double.NaN;
            for (Word w : row.words()) {
                if (!line.isEmpty()) line.append(w.x() - end > 12 ? "   " : " ");
                line.append(w.text());
                end = w.end();
            }
            String hidden = PdfText.mask(line.toString());
            out.append(i + 1).append(": ").append(hidden, 0, Math.min(180, hidden.length())).append('\n');
        }
        String hint = most[0] == 0 ? "" : "Hint: in dates of three numbers, the first is " + size(most[0]) + ", the second " + size(most[1]) + ".\n";
        return hint + out;
    }

    private static String size(int most) {
        return most > 31 ? "a year" : most > 12 ? "sometimes over 12, so a day" : "never over 12";
    }

    /** The shape a helper sees in a page. Its line numbers become the words printed there, which the next statement will have too. */
    static Shape from(Object reply, List<Row> page) {
        if (!(reply instanceof Map<?, ?> m) || !(m.get("date_word") instanceof Number n)) throw new IllegalArgumentException("The model's answer could not be read.");
        int at = n.intValue();
        String order = String.valueOf(m.get("date_order")), amounts = String.valueOf(m.get("amounts"));
        if (at < 0 || at > 4 || !ORDERS.contains(order) || !AMOUNTS.contains(amounts)) throw new IllegalArgumentException("The model's answer could not be read.");
        Shape plain = new Shape(at, order, amounts, List.of(), List.of(), List.of());
        List<Row> rows = plain.apply(page);
        return new Shape(at, order, amounts, labels(m.get("opening_lines"), rows, true, 3), labels(m.get("closing_lines"), rows, false, 3),
                labels(m.get("not_payment_lines"), rows, true, MOST_LABELS));
    }

    private static List<String> labels(Object numbers, List<Row> rows, boolean first, int most) {
        Set<String> out = new LinkedHashSet<>();
        if (numbers instanceof List<?> list)
            for (Object o : list)
                if (o instanceof Number n && n.intValue() >= 1 && n.intValue() <= rows.size() && out.size() < most) {
                    String label = label(rows.get(n.intValue() - 1).words(), first);
                    if (!label.isEmpty()) out.add(label);
                }
        return List.copyOf(out);
    }

    /** The words just before a line's first (or last) amount. A line of labels alone, its figures printed below: its first (or last) label. */
    private static String label(List<Word> words, boolean first) {
        List<List<Word>> groups = new ArrayList<>(List.of(new ArrayList<>()));
        boolean money = words.stream().anyMatch(w -> PdfWords.money(w) != null);
        for (Word w : words) {
            List<Word> now = groups.getLast();
            boolean apart = !now.isEmpty() && w.x() - now.getLast().end() > 12;
            if (money ? PdfWords.money(w) != null : apart) groups.add(now = new ArrayList<>());
            if (PdfWords.money(w) == null) now.add(w);
        }
        if (money) groups.removeLast(); // what follows the last amount
        groups.replaceAll(g -> {
            List<Word> kept = new ArrayList<>();
            for (Word w : g) {
                if (!plain(w).isEmpty()) kept.add(w);
                else if (!kept.isEmpty()) break; // a date or number inside it changes every month
            }
            return kept;
        });
        groups.removeIf(List::isEmpty);
        if (groups.isEmpty()) return "";
        List<Word> g = first ? groups.getFirst() : groups.getLast();
        return String.join(" ", g.stream().limit(5).map(Shape::plain).toList());
    }

    /** A word's letters, in small ones; "" for a word with a digit in it or with none. */
    private static String plain(Word w) {
        return w.text().matches(".*\\d.*") ? "" : w.text().replaceAll("[^\\p{L}\\p{M}]", "").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ keeping

    public String json() {
        return Json.write(Store.map("dateWord", dateWord, "order", order, "amounts", amounts, "opening", opening, "closing", closing, "skip", skip));
    }

    /** A shape as it was kept, or as the page sent it back: anything out of the ordinary is refused. */
    public static Shape parse(String json) {
        if (json.length() > 4000 || !(Json.parse(json) instanceof Map<?, ?> m) || !(m.get("dateWord") instanceof Number n) || n.intValue() < 0 || n.intValue() > 4
                || !ORDERS.contains(m.get("order")) || !AMOUNTS.contains(m.get("amounts"))) throw new IllegalArgumentException("That kind of statement is not known.");
        return new Shape(n.intValue(), (String) m.get("order"), (String) m.get("amounts"), words(m.get("opening")), words(m.get("closing")), words(m.get("skip")));
    }

    private static List<String> words(Object o) {
        if (!(o instanceof List<?> l) || l.size() > MOST_LABELS || !l.stream().allMatch(x -> x instanceof String s && s.length() <= 200 && s.matches("[\\p{L}\\p{M} ]+")))
            throw new IllegalArgumentException("That kind of statement is not known.");
        return l.stream().map(String.class::cast).toList();
    }

    // ------------------------------------------------------------------ using

    /** The page in words AnyStatement knows: dates first and as 2026-11-03, amounts as 1234.56, and balances by their English names. */
    List<Row> apply(List<Row> page) {
        return page.stream().map(r -> {
            List<Word> words = new ArrayList<>(r.words());
            Dated d = date(words, dateWord, order);
            if (d != null) {
                List<Word> rest = new ArrayList<>(words.subList(0, dateWord));
                rest.removeIf(w -> w.text().matches("[\\d.)#]+")); // a row number
                double x = words.getFirst().x();
                rest.addAll(words.subList(dateWord + d.words(), words.size()));
                words = rest;
                words.addFirst(new Word(x - 2, x - 1, d.text()));
            }
            for (int i = d == null ? 0 : 1; i < words.size(); i++) {
                Dated other = date(words, i, order); // the period, or a second date
                if (other != null && other.words() == 1 && other.year() && !words.get(i).text().matches("\\d+")) words.set(i, new Word(words.get(i).x(), words.get(i).end(), other.text()));
            }
            words = amounts(words, d == null ? 0 : 1);
            for (String label : opening) words = named(words, label, closing.contains(label) ? "Balance on" : "Opening balance", false);
            for (String label : closing) if (!opening.contains(label)) words = named(words, label, "Closing balance", false);
            for (String label : skip) if (!opening.contains(label) && !closing.contains(label)) words = named(words, label, "Sub total", true);
            return new Row(r.page(), r.y(), words);
        }).toList();
    }

    private static List<Word> named(List<Word> words, String label, String name, boolean atStart) {
        List<String> wanted = List.of(label.split(" "));
        int from = atStart && !words.isEmpty() && words.getFirst().text().matches("\\d{4}-\\d\\d-\\d\\d") ? 1 : 0;
        for (int i = from; i + wanted.size() <= words.size() && (!atStart || i == from); i++) {
            if (!words.subList(i, i + wanted.size()).stream().map(Shape::plain).toList().equals(wanted)) continue;
            List<Word> out = new ArrayList<>(words.subList(0, i));
            out.add(new Word(words.get(i).x(), words.get(i + wanted.size() - 1).end(), name));
            out.addAll(words.subList(i + wanted.size(), words.size()));
            return out;
        }
        return words;
    }

    private static final Pattern WHOLE = Pattern.compile("(?i)([-+−(]?)([£€$₹]?)(\\d{1,3}(?:[,.']\\d{2,3})+|\\d{1,8})(\\)?)(-|cr|dr)?");

    private List<Word> amounts(List<Word> words, int from) {
        if (amounts.equals("plain")) return words;
        List<Word> out = new ArrayList<>(words);
        if (amounts.equals("apostrophes")) out.replaceAll(w -> new Word(w.x(), w.end(), w.text().matches("[-+−]?\\d{1,3}(['’]\\d{3})+[.,]\\d\\d\\S{0,2}") ? w.text().replaceAll("['’]", "") : w.text()));
        if (amounts.equals("spaces"))
            for (int i = out.size() - 1; i > from; i--) {
                Word w = out.get(i), before = out.get(i - 1);
                if (w.text().matches("\\d{3}(\\d{3})*[.,]\\d\\d\\S{0,2}") && before.text().matches("[-+−]?\\d{1,3}") && w.x() - before.end() < 9)
                    out.set(i - 1, new Word(before.x(), out.remove(i).end(), before.text() + w.text().replace(',', '.')));
            }
        if (amounts.equals("whole")) // only figures in columns of their own at the end of a line: a number in a description is not money
            for (int i = out.size() - 1; i >= from; i--) {
                Word w = out.get(i);
                Matcher m = WHOLE.matcher(w.text());
                if (!m.matches() || (i > 0 && w.x() - out.get(i - 1).end() <= 12)) break; // "GROCER 24"
                out.set(i, new Word(w.x(), w.end(), m.group(1) + m.group(2) + m.group(3).replaceAll("[,.']", "") + ".00" + m.group(4) + Objects.requireNonNullElse(m.group(5), "")));
            }
        return out;
    }

    private record Dated(String text, int words, boolean year) {}

    private static final Pattern PARTS = Pattern.compile("(\\d{1,4})[/.-](\\d{1,2})(?:[/.-](\\d{2,4}))?[.,]?");
    private static final Pattern TOGETHER = Pattern.compile("(\\d{2})(\\d{2})(\\d{2})(\\d{2})?");
    private static final Pattern NAMED = Pattern.compile("(?i)(\\d{1,4})[ /.-]*(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[ ,/.-]*(\\d{1,4})");
    private static final Pattern NAMED_FIRST = Pattern.compile("(?i)(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[ ,/.-]*(\\d{1,2})[ ,/.-]+(\\d{2,4})");

    /** The date at a word. One with no year stays as day/month, for AnyStatement to work the year out. */
    private static Dated date(List<Word> words, int at, String order) {
        for (int n = Math.min(3, words.size() - at); n > 0; n--) {
            String s = String.join(" ", words.subList(at, at + n).stream().map(Word::text).toList());
            Matcher m;
            String[] p = null;
            if (n == 1 && (m = PARTS.matcher(s)).matches()) {
                if (m.group(3) == null && s.contains(".") && !s.endsWith(".")) return null; // an amount
                p = new String[] {m.group(1), m.group(2), m.group(3)};
            } else if (n == 1 && (m = TOGETHER.matcher(s)).matches())
                p = m.group(4) == null ? new String[] {m.group(1), m.group(2), m.group(3)}
                        : order.startsWith("year") ? new String[] {m.group(1) + m.group(2), m.group(3), m.group(4)} : new String[] {m.group(1), m.group(2), m.group(3) + m.group(4)};
            if (p != null) {
                String[] d = switch (order) {
                    case "month_day_year" -> new String[] {p[2], p[0], p[1]};
                    case "year_month_day" -> p[2] == null ? new String[] {null, p[0], p[1]} : p;
                    default -> new String[] {p[2], p[1], p[0]};
                };
                return made(d[0], Integer.parseInt(d[1]), Integer.parseInt(d[2]), n);
            }
            if ((m = NAMED_FIRST.matcher(s)).matches()) return made(m.group(3), month(m.group(1)), Integer.parseInt(m.group(2)), n);
            if ((m = NAMED.matcher(s)).matches()) {
                boolean year = m.group(1).length() == 4 || order.startsWith("year");
                return made(m.group(year ? 1 : 3), month(m.group(2)), Integer.parseInt(m.group(year ? 3 : 1)), n);
            }
        }
        return null;
    }

    private static int month(String name) {
        return "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(name.toLowerCase(Locale.ROOT)) / 3 + 1;
    }

    private static Dated made(String year, int month, int day, int words) {
        try {
            if (year == null) return new Dated("%02d/%02d".formatted(LocalDate.of(2024, month, day).getDayOfMonth(), month), words, false);
            int y = Integer.parseInt(year);
            if (year.length() == 2) y += 2000;
            return y < 2000 || y > 2100 ? null : new Dated(LocalDate.of(y, month, day).toString(), words, true);
        } catch (DateTimeException notADate) {
            return null;
        }
    }

    // ------------------------------------------------------------------ reading with one

    /**
     * Reads a page AnyStatement refused: with the shapes already kept, then with a new one from the helper. Null when
     * none is proved by the statement's own figures.
     */
    static AnyStatement.Found read(List<Row> page, long[] typed, LocalDate today, List<String> kept, Helper helper) throws IOException {
        if (!likely(page)) return null;
        for (String json : kept) {
            try {
                return Shape.parse(json).found(page, typed, today);
            } catch (IllegalArgumentException | ArithmeticException notThisOne) {
                // the next
            }
        }
        if (helper == null) return null;
        List<Row> joined = page.stream().map(r -> new Row(r.page(), r.y(), PdfWords.joined(r.words()))).toList();
        Shape s = from(helper.ask(SYSTEM, masked(joined), FORM), joined);
        // Sums say nothing about dates, so the order is not left to the model: the one that keeps the payments closest
        // together comes first, and its own choice only settles a tie.
        AnyStatement.NeedsBalances ends = null;
        for (String order : IntStream.range(-1, 3).mapToObj(i -> i < 0 ? s.order : ORDERS.get(i)).distinct()
                .sorted(Comparator.comparingLong(o -> span(joined, s.dateWord, o))).toList()) {
            try {
                return new Shape(s.dateWord, order, s.amounts, s.opening, s.closing, s.skip).found(page, typed, today);
            } catch (AnyStatement.NeedsBalances e) {
                if (ends == null) ends = e;
            } catch (IllegalArgumentException | ArithmeticException notProved) {
                // the next order, or none
            }
        }
        if (ends != null && typed == null) throw ends;
        return null;
    }

    /** The days from the first date to the last in this order; the most there is when a dated line makes no date in it. */
    private static long span(List<Row> page, int at, String order) {
        long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
        for (Row r : page) {
            if (at >= r.words().size() || ORDERS.stream().allMatch(o -> date(r.words(), at, o) == null)) continue;
            Dated d = date(r.words(), at, order);
            if (d == null) return Long.MAX_VALUE;
            if (!d.year()) continue;
            long day = LocalDate.parse(d.text()).toEpochDay();
            first = Math.min(first, day);
            last = Math.max(last, day);
        }
        return first > last ? 0 : last - first;
    }

    private AnyStatement.Found found(List<Row> page, long[] typed, LocalDate today) {
        if (span(page, dateWord, order) == Long.MAX_VALUE) throw new IllegalArgumentException("Some dates on this statement could not be read.");
        AnyStatement.Found f = AnyStatement.read(apply(page), typed, today);
        String all = String.join("\n", page.stream().map(Row::text).toList()), site = AnyStatement.site(all);
        boolean named = !f.bank().isEmpty();
        // Spelled out rather than taken from the JSON, so the phone makes the same key.
        String said = String.join(";", String.valueOf(dateWord), order, amounts, String.join(",", opening), String.join(",", closing), String.join(",", skip));
        // The bank is part of the key: two banks may share a shape, and must not share an account.
        String key = (named ? (site.isEmpty() ? f.bank().toLowerCase(Locale.ROOT) : site) : "Bank not named") + "|shape|" + Integer.toHexString(said.hashCode()) + (f.card() ? "|card" : "");
        return new AnyStatement.Found(key, f.bank(), f.card(), f.country(), f.rows(), f.opening(), f.closing(), json());
    }
}
