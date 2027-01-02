package spend.statements;

import spend.money.Country;
import spend.money.Store;
import spend.statements.PdfWords.Money;
import spend.statements.PdfWords.Row;
import spend.statements.PdfWords.Word;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a statement from a bank the app has no reader for. Nobody describes the layout: rows are lines that
 * start with a date, amounts line up in columns, and every way of naming those columns (money out, money in,
 * amount, balance) is tried. One is accepted only when the figures the statement prints prove it: each
 * balance follows from the one before, and the rows lead from the opening balance to the closing one or add
 * up to the printed totals. Anything that is not a statement, or was read wrongly, fails that and is refused.
 *
 * What is remembered about a layout is a key made of its column headings and the bank's web address, never
 * code and never anything about the person. The proof is done afresh for every file.
 */
public final class AnyStatement {
    /**
     * @param key     names this layout, or "" when it has no headings to know it by
     * @param opening the balance before the first row (what is owed on a card is negative), or null
     * @param shape   the {@link Shape} it was read with, or "" when it needed none
     */
    public record Found(String key, String bank, boolean card, Country country, List<Csv.Row> rows, Long opening, Long closing, String shape) {
        Found(String key, String bank, boolean card, Country country, List<Csv.Row> rows, Long opening, Long closing) {
            this(key, bank, card, country, rows, opening, closing, "");
        }

        /** Whether the next one like it may be imported without asking: only when the statement says whose it is. */
        public boolean known() {
            return !key.isEmpty() && (shape.isEmpty() || !bank.isEmpty());
        }

        public String suggestedAccount() {
            return bank.isEmpty() ? "" : bank + (card ? " credit card" : "");
        }
    }

    /** The rows were found, but not the opening and closing balances to prove them with. */
    public static final class NeedsBalances extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        public final int rows;

        NeedsBalances(int rows) {
            super("Found " + rows + (rows == 1 ? " payment" : " payments") + ", but not the statement's opening and closing balance. "
                    + "Type them as printed, so the payments can be checked.");
            this.rows = rows;
        }
    }

    private enum Role { OUT, IN, AMOUNT, BALANCE }

    /** A line of the table: where its date came from, its words, and the amounts by column. */
    private static final class Line {
        LocalDate date;
        final List<String> text = new ArrayList<>();
        final Map<Role, Money> money = new EnumMap<>(Role.class);

        boolean priced() {
            return money.containsKey(Role.OUT) || money.containsKey(Role.IN) || money.containsKey(Role.AMOUNT);
        }
    }

    /** A line of the page, looked at once: its date (and how many words that took) and its amounts. */
    private record Seen(Row row, LocalDate date, int dateWords, List<Money> money, List<Integer> column, boolean skip) {}

    private record Proof(List<Csv.Row> rows, Long opening, Long closing, int lost, String signature) {}

    private static final int MAX_COLUMNS = 6, MAX_ROWS = 20_000;

    private static final Pattern DATE_HEAD = Pattern.compile("(transaction |txn |tran |trans |posting |posted |value )?(date|dt)|posted|when|received by us");
    private static final Pattern TEXT_HEAD = Pattern.compile("(transaction )?(description|details|remarks|particulars)|transactions?|narration|payee"
            + "|merchant|payment type and details|type|reference|(chq|cheque)( ?/ ?ref)?( no)?|chq/refno");
    private static final Pattern OUT_HEAD = Pattern.compile("(paid|money|payments) out|(withdrawals?|debits?)( amt| amount)?|dr|out|spent");
    private static final Pattern IN_HEAD = Pattern.compile("(paid|money|payments) in|(deposits?|credits?)( amt| amount)?|cr|in|received");
    private static final Pattern AMOUNT_HEAD = Pattern.compile("(transaction )?amount( in)?|amt");
    private static final Pattern BALANCE_HEAD = Pattern.compile("((closing|running|account|available) )?(balance|bal)");

    private static final Pattern OPENING = Pattern.compile("(?i)\\b(opening bal(ance)?|previous (statement )?balance|start(ing)? balance"
            + "|(balance )?brought forward|balance b/f|last statement balance|balance (from|on) (your )?(last|previous) statement|balance (on|at|as of|as at)\\b)");
    private static final Pattern CLOSING = Pattern.compile("(?i)\\b(closing bal(ance)?|new balance|end(ing)? balance|(balance )?carried forward"
            + "|balance c/f|statement balance|total balance|current balance|balance (on|at|as of|as at)\\b)");
    private static final Pattern ALL_OUT = Pattern.compile("(?i)\\b((total )?(money|paid|payments) out|(total )?(withdrawals|debits)|total (outgoings|spent|purchases))\\b");
    private static final Pattern ALL_IN = Pattern.compile("(?i)\\b((total )?(money|paid|payments) in|(total )?(deposits|credits)|total (income|received|payments received))\\b");
    /** Lines inside the table that state a figure and are not payments. */
    private static final Pattern NOT_A_PAYMENT = Pattern.compile("(?i)^\\W*(total\\b(?!\\s+(fitness|energies|wine))|sub ?total|opening bal|closing bal|previous (statement )?balance"
            + "|new balance|start(ing)? balance|end(ing)? balance|(balance )?(brought|carried) forward|balance [bc]/f|statement balance|page \\d).*");
    private static final Pattern CARD = Pattern.compile("(?i)\\b(credit limit|minimum payment|credit card statement|card statement)\\b");
    private static final Pattern SITE = Pattern.compile("(?i)(?<![@\\w.-])(?:https?://)?(?:www\\.)?([a-z0-9-]{2,40})\\.(?:com|co\\.uk|co\\.in|bank\\.in|bank|in|uk|net|org)\\b");

    /** As people write them; the first found on the statement, outside its payments, names the account. */
    private static final List<String> BANKS = List.of("American Express", "Amex", "Barclaycard", "Barclays", "Lloyds", "Halifax", "Bank of Scotland",
            "NatWest", "Royal Bank of Scotland", "Santander", "Starling", "Revolut", "Nationwide", "First Direct", "Chase", "TSB", "Metro Bank",
            "Co-operative Bank", "Virgin Money", "M&S Bank", "Tesco Bank", "Sainsbury's Bank", "Wise", "Zopa", "Capital One", "Vanquis", "Monzo", "HSBC",
            "State Bank of India", "ICICI", "Axis Bank", "Kotak", "HDFC", "Canara Bank", "Indian Overseas Bank", "Indian Bank", "Punjab National Bank",
            "Bank of Baroda", "Union Bank of India", "City Union Bank", "IDFC First", "IndusInd", "Yes Bank", "Federal Bank", "Karur Vysya", "South Indian Bank");

    private AnyStatement() {}

    /** @param typed the opening and closing balance as the person typed them, or null */
    public static Found read(List<Row> page, long[] typed, LocalDate today) {
        if (page.isEmpty()) throw new IllegalArgumentException("No text found. This PDF may be a scanned image.");
        if (page.size() > MAX_ROWS) throw new IllegalArgumentException("This PDF is too long to be a statement.");
        List<Row> rows = page.stream().map(r -> new Row(r.page(), r.y(), PdfWords.joined(r.words()))).toList();
        String all = String.join("\n", rows.stream().map(Row::text).toList());
        boolean card = CARD.matcher(all).find();
        LocalDate end = lastFullDate(rows, today);

        int start = 0;
        String headings = "";
        for (int i = 0; i < rows.size() && headings.isEmpty(); i++) {
            headings = headings(rows.get(i));
            if (!headings.isEmpty()) start = i + 1;
        }
        // Some print the day the bank received it first, then the day it was made: the second is the one to keep.
        List<String> dates = Arrays.stream(headings.split(",")).filter(h -> DATE_HEAD.matcher(h).matches()).toList();
        boolean second = dates.size() > 1 && dates.get(1).equals("transaction date");
        List<Seen> seen = look(rows, start, second, end, today);
        long dated = seen.stream().filter(s -> s.date() != null && !s.skip()).count();
        int columns = seen.stream().flatMap(s -> s.column().stream()).mapToInt(c -> c + 1).max().orElse(0);
        if (dated == 0 || columns == 0)
            throw new IllegalArgumentException("This does not look like a bank statement: no table of dates and amounts was found.");

        Set<Long> openings = figures(rows, OPENING, card), closings = figures(rows, CLOSING, card);
        if (typed != null) {
            openings = Set.of(card ? -typed[0] : typed[0]);
            closings = Set.of(card ? -typed[1] : typed[1]);
        }
        Set<Long> outs = totals(rows, ALL_OUT), ins = totals(rows, ALL_IN);

        // A column may only be left out when few rows use it (an amount inside a description): leaving out a
        // balance column would hide that its figures disagree.
        boolean balanceHeading = Arrays.stream(headings.split(",")).anyMatch(h -> BALANCE_HEAD.matcher(h).matches());
        long[] filled = new long[columns];
        for (Seen s : seen)
            if (s.date() != null && !s.skip()) s.column().stream().filter(c -> c >= 0).distinct().forEach(c -> filled[c]++);

        List<Proof> proofs = new ArrayList<>();
        int unproved = 0; // most rows found by a reading whose balances follow on, but whose ends are not stated
        for (Role[] roles : assignments(columns)) {
            if (balanceHeading && !roleOf(roles, Role.BALANCE)) continue;
            if (java.util.stream.IntStream.range(0, columns).anyMatch(c -> roles[c] == null && filled[c] * 2 >= dated)) continue;
            for (boolean undated : new boolean[] {false, true}) {
                List<Line> lines = lines(seen, roles, undated);
                if (lines.isEmpty()) continue;
                int lost = (int) seen.stream().filter(s -> !s.skip() && s.date() != null)
                        .flatMap(s -> s.column().stream()).filter(c -> c >= 0 && roles[c] == null).count();
                // The dates say which way the list runs; only a list within one day is tried both ways.
                int runs = lines.getFirst().date.compareTo(lines.getLast().date);
                for (boolean newestFirst : runs == 0 ? new boolean[] {false, true} : new boolean[] {runs > 0})
                    for (int sense : roleOf(roles, Role.AMOUNT) ? new int[] {1, -1} : new int[] {1}) {
                        List<Line> ordered = newestFirst ? lines.reversed() : lines;
                        Object r = prove(ordered, sense, card, openings, closings, outs, ins);
                        if (r instanceof Proof p) proofs.add(new Proof(p.rows(), p.opening(), p.closing(), lost, p.signature()));
                        else if (r instanceof Integer n && lost == 0) unproved = Math.max(unproved, n);
                    }
            }
        }
        if (proofs.isEmpty()) {
            boolean nothingToCheck = (openings.isEmpty() || closings.isEmpty()) && (outs.isEmpty() || ins.isEmpty());
            if (typed == null && nothingToCheck) throw new NeedsBalances(unproved > 0 ? unproved : (int) dated);
            throw new IllegalArgumentException("The payments read do not add up to the balances on this statement, so nothing was imported.");
        }
        int least = proofs.stream().mapToInt(Proof::lost).min().orElse(0);
        List<Proof> best = proofs.stream().filter(p -> p.lost() == least).toList();
        if (best.stream().map(Proof::signature).distinct().count() > 1)
            throw new IllegalArgumentException("This statement can be read in more than one way, so nothing was imported.");

        String outside = outside(rows, seen, start);
        Country country = Pattern.compile("(?i)₹|\\bINR\\b|\\bIFSC\\b|\\bRs\\.").matcher(all).find() ? Country.INDIA : Country.UK;
        String site = site(outside), known = bank(outside, site), bank = known.isEmpty() ? named(rows, start) : known;
        String key = headings.isEmpty() || (site.isEmpty() && bank.isEmpty()) ? ""
                : (site.isEmpty() ? bank.toLowerCase(Locale.ROOT) : site) + "|" + headings + (card ? "|card" : "");
        Proof p = best.getFirst();
        List<Csv.Row> read = p.rows();
        if (country == Country.INDIA)
            read = read.stream().map(r -> new Csv.Row(r.date(), Narration.clean(r.description()), r.pence(), r.externalId())).toList();
        return new Found(key, bank, card, country, read, p.opening(), p.closing());
    }

    // ------------------------------------------------------------------ the page

    /** The known headings of a table's heading line, in order, or "" for any other line. */
    static String headings(Row row) {
        List<String> words = row.words().stream().map(w -> Csv.heading(w.text()).replaceAll("[£₹$€:]", "").strip())
                .filter(w -> !w.isEmpty()).toList();
        if (row.words().stream().anyMatch(w -> PdfWords.money(w) != null)) return "";
        List<String> found = new ArrayList<>();
        boolean date = false, money = false;
        for (int i = 0; i < words.size(); ) {
            int used = 0;
            for (int n = Math.min(5, words.size() - i); n > 0 && used == 0; n--) {
                String phrase = String.join(" ", words.subList(i, i + n));
                boolean isDate = DATE_HEAD.matcher(phrase).matches();
                boolean isMoney = OUT_HEAD.matcher(phrase).matches() || IN_HEAD.matcher(phrase).matches() || AMOUNT_HEAD.matcher(phrase).matches();
                if (!isDate && !isMoney && !BALANCE_HEAD.matcher(phrase).matches() && !TEXT_HEAD.matcher(phrase).matches()) continue;
                date |= isDate;
                money |= isMoney;
                found.add(phrase);
                used = n;
            }
            i += Math.max(1, used);
        }
        return date && money && found.size() >= 3 ? String.join(",", found) : "";
    }

    /** Finds each line's date and amounts, and groups the amounts that sit under each other into columns. */
    private static List<Seen> look(List<Row> rows, int start, boolean second, LocalDate end, LocalDate today) {
        List<double[]> spans = new ArrayList<>(); // from, to, how many
        List<Seen> first = new ArrayList<>();
        boolean begun = false;
        int yearless = -1; // the last line that began with a date without its year
        for (int i = start; i < rows.size(); i++) {
            Row row = rows.get(i);
            Dated d = dateAt(row.words(), 0, end, today);
            // A narrow date column prints the year under the day: "01 Oct", then "2026" in front of the next line.
            Seen above = yearless < 0 ? null : first.get(yearless);
            if (d == null && above != null && row.words().getFirst().text().matches("20\\d\\d")
                    && row.page() == above.row().page() && row.y() - above.row().y() < 30
                    && row.words().getFirst().x() < above.row().words().get(above.dateWords() - 1).end()) {
                LocalDate right = above.date();
                try {
                    LocalDate printed = right.withYear(Integer.parseInt(row.words().getFirst().text()));
                    if (!printed.isAfter(today.plusDays(2))) right = printed;
                } catch (DateTimeException notADate) {
                    // the year worked out stays
                }
                first.set(yearless, new Seen(above.row(), right, above.dateWords(), above.money(), above.column(), above.skip()));
                List<Money> more = row.words().stream().skip(1).map(PdfWords::money).filter(Objects::nonNull).toList();
                for (Money m : more) add(spans, m);
                first.add(new Seen(row, null, 1, more, List.of(), false));
                yearless = -1;
                continue;
            }
            // The amounts may stand on a line of their own between the day and its year.
            if (d != null) yearless = d.year() ? -1 : first.size();
            Dated next = second && d != null ? dateAt(row.words(), d.words(), end, today) : null;
            if (next != null) d = new Dated(next.date(), d.words() + next.words(), next.year());
            String rest = String.join(" ", row.words().subList(d == null ? 0 : d.words(), row.words().size()).stream().map(Word::text).toList());
            boolean skip = !headings(row).isEmpty() || NOT_A_PAYMENT.matcher(rest).matches();
            begun |= d != null && !skip;
            List<Money> money = skip || !begun ? List.of()
                    : row.words().stream().map(PdfWords::money).filter(Objects::nonNull).toList();
            for (Money m : money) add(spans, m);
            first.add(new Seen(row, d == null ? null : d.date(), d == null ? 0 : d.words(), money, List.of(), skip));
        }
        // Amounts inside descriptions make columns too. The real ones are the fullest.
        List<double[]> kept = spans.stream().sorted(Comparator.comparingDouble((double[] s) -> -s[2]).thenComparingDouble(s -> -s[0]))
                .limit(MAX_COLUMNS).sorted(Comparator.comparingDouble(s -> s[0])).toList();
        return first.stream().map(s -> new Seen(s.row(), s.date(), s.dateWords(), s.money(), s.money().stream().map(m -> {
            for (int c = 0; c < kept.size(); c++)
                if (m.x() < kept.get(c)[1] && m.end() > kept.get(c)[0]) return c;
            return -1;
        }).toList(), s.skip())).toList();
    }

    private static void add(List<double[]> spans, Money m) {
        double[] into = {m.x(), m.end(), 1};
        for (Iterator<double[]> it = spans.iterator(); it.hasNext();) {
            double[] s = it.next();
            if (s[0] < into[1] && s[1] > into[0]) {
                into = new double[] {Math.min(s[0], into[0]), Math.max(s[1], into[1]), s[2] + into[2]};
                it.remove();
            }
        }
        spans.add(into);
    }

    /** Every way to name the columns: an amount column, or money out and in, each with or without a balance. */
    private static List<Role[]> assignments(int columns) {
        List<Role[]> out = new ArrayList<>();
        for (List<Role> set : List.of(List.of(Role.OUT, Role.IN, Role.BALANCE), List.of(Role.AMOUNT, Role.BALANCE), List.of(Role.OUT, Role.IN),
                List.of(Role.AMOUNT), List.of(Role.OUT, Role.BALANCE), List.of(Role.IN, Role.BALANCE)))
            place(set, 0, new Role[columns], out);
        return out;
    }

    private static void place(List<Role> set, int at, Role[] roles, List<Role[]> out) {
        if (at == set.size()) {
            out.add(roles.clone());
            return;
        }
        for (int c = 0; c < roles.length; c++) {
            if (roles[c] != null) continue;
            roles[c] = set.get(at);
            place(set, at + 1, roles, out);
            roles[c] = null;
        }
    }

    private static boolean roleOf(Role[] roles, Role wanted) {
        return Arrays.asList(roles).contains(wanted);
    }

    /** The payments, with the columns named. undated: a date is printed once for several payments below it. */
    private static List<Line> lines(List<Seen> seen, Role[] roles, boolean undated) {
        List<Line> out = new ArrayList<>();
        Line open = null;
        LocalDate date = null;
        Row last = null;
        int extra = 0;
        for (Seen s : seen) {
            if (s.skip() || (last != null && last.page() != s.row().page())) open = null;
            if (s.skip()) continue;
            Map<Role, Money> money = new EnumMap<>(Role.class);
            Set<Double> used = new HashSet<>();
            for (int i = 0; i < s.money().size(); i++) {
                int c = s.column().get(i);
                if (c < 0 || roles[c] == null || money.containsKey(roles[c])) continue;
                money.put(roles[c], s.money().get(i));
                used.add(s.money().get(i).x());
            }
            boolean priced = money.containsKey(Role.OUT) || money.containsKey(Role.IN) || money.containsKey(Role.AMOUNT);
            String text = String.join(" ", s.row().words().stream().skip(s.dateWords()).filter(w -> !used.contains(w.x())).map(Word::text).toList());
            if (s.date() != null) {
                date = s.date();
                open = new Line();
                open.date = date;
                out.add(open);
                extra = 0;
            } else if (undated && priced && date != null && (open == null || open.priced())) {
                open = new Line();
                open.date = date;
                out.add(open);
                extra = 0;
            } else if (open == null || (open.priced() && !money.isEmpty())
                    || (open.priced() && (++extra > 3 || s.row().y() - last.y() > 24))) {
                last = s.row();
                if (open != null && open.priced()) open = null;
                continue;
            }
            if (!text.isBlank()) open.text.add(text);
            open.money.putAll(money);
            last = s.row();
        }
        out.removeIf(l -> !l.priced());
        return out;
    }

    // ------------------------------------------------------------------ the proof

    /** A Proof; or how many rows were read when only the statement's own ends are missing; or null. */
    private static Object prove(List<Line> lines, int sense, boolean card, Set<Long> openings, Set<Long> closings, Set<Long> outs, Set<Long> ins) {
        boolean balances = lines.stream().anyMatch(l -> l.money.containsKey(Role.BALANCE));
        boolean signs = lines.stream().map(l -> l.money.get(Role.AMOUNT)).anyMatch(m -> m != null && m.sign() != 0);
        boolean minus = lines.stream().map(l -> l.money.get(Role.AMOUNT)).anyMatch(m -> m != null && m.sign() < 0);
        boolean amounts = lines.stream().anyMatch(l -> l.money.containsKey(Role.AMOUNT));
        // With no signs printed, the balance says which way each payment went; without one, all are spending.
        boolean byBalance = amounts && !signs && balances;
        if (byBalance && (sense < 0 || lines.stream().anyMatch(l -> !l.money.containsKey(Role.BALANCE)))) return null;

        List<Long> starts = new ArrayList<>(openings);
        if (balances) starts.add(null); // work it out from the first balance
        Object result = null;
        for (Long start : starts)
            for (int firstWay : byBalance && start == null ? new int[] {-1, 1} : new int[] {-1}) {
                long[] pence = new long[lines.size()];
                Long running = start, opening = start;
                long out = 0, in = 0, since = 0;
                boolean follows = true;
                for (int i = 0; i < pence.length && follows; i++) {
                    Line l = lines.get(i);
                    Money printed = l.money.get(Role.BALANCE);
                    Long balance = printed == null ? null : balance(printed, card);
                    if (byBalance) {
                        long a = l.money.get(Role.AMOUNT).pence();
                        if (running == null) running = opening = balance - firstWay * a;
                        pence[i] = running + a == balance ? a : -a;
                    } else pence[i] = pence(l, sense, signs, minus);
                    since += pence[i];
                    if (running == null && balance != null) {
                        opening = balance - since;
                        running = balance;
                    } else if (running != null) {
                        running += pence[i];
                        follows = balance == null || running.equals(balance);
                    }
                    if (pence[i] > 0) in += pence[i];
                    else out -= pence[i];
                }
                if (!follows) continue;
                boolean ends = opening != null && openings.contains(opening) && closings.contains(running);
                boolean sums = outs.contains(out) && ins.contains(in);
                if (ends || sums) {
                    List<Csv.Row> rows = new ArrayList<>();
                    List<String> signature = new ArrayList<>();
                    for (int i = 0; i < pence.length; i++) {
                        signature.add(lines.get(i).date + " " + pence[i]);
                        if (pence[i] != 0) rows.add(new Csv.Row(lines.get(i).date, describe(lines.get(i).text), pence[i], ""));
                    }
                    Collections.sort(signature);
                    if (!rows.isEmpty()) return new Proof(rows, opening, running, 0, String.join(";", signature));
                }
                if (balances && lines.size() > 1) result = Math.max(result instanceof Integer n ? n : 0, lines.size());
            }
        return result;
    }

    private static long pence(Line l, int sense, boolean signs, boolean minus) {
        Money amount = l.money.get(Role.AMOUNT);
        if (amount == null) {
            Money out = l.money.get(Role.OUT), in = l.money.get(Role.IN);
            return (in == null ? 0 : in.pence()) - (out == null ? 0 : out.pence());
        }
        // Where some amounts carry a sign, those without one go the other way.
        int way = !signs ? -1 : amount.sign() != 0 ? amount.sign() : minus ? 1 : -1;
        return sense * way * amount.pence();
    }

    /** A bank balance is yours unless marked overdrawn; a card's is owed unless marked as credit. */
    private static long balance(Money m, boolean card) {
        if (card) return m.sign() == 0 ? -m.pence() : m.pence();
        return m.signed();
    }

    /** The figures printed beside or under a label, as balances. */
    private static Set<Long> figures(List<Row> rows, Pattern label, boolean card) {
        Set<Long> out = new LinkedHashSet<>();
        for (Money m : beside(rows, label)) out.add(balance(m, card));
        return out;
    }

    private static Set<Long> totals(List<Row> rows, Pattern label) {
        Set<Long> out = new LinkedHashSet<>();
        for (Money m : beside(rows, label)) out.add(m.pence());
        return out;
    }

    private static List<Money> beside(List<Row> rows, Pattern label) {
        List<Money> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (!headings(row).isEmpty()) continue;
            Matcher m = label.matcher(row.text());
            while (m.find()) {
                int at = 0, from = -1, to = -1; // the label's words
                for (int w = 0; w < row.words().size(); w++) {
                    int next = at + row.words().get(w).text().length();
                    if (next > m.start() && at < m.end()) {
                        if (from < 0) from = w;
                        to = w;
                    }
                    at = next + 1;
                }
                if (from < 0) continue;
                Money right = null;
                for (int w = to + 1; w < row.words().size() && right == null; w++) right = PdfWords.money(row.words().get(w));
                if (right != null) {
                    out.add(right);
                    continue;
                }
                // A summary may print its labels in one line and the figures in the next.
                double x = row.words().get(from).x(), end = row.words().get(to).end();
                for (int below = i + 1; below <= i + 2 && below < rows.size(); below++) {
                    Money nearest = rows.get(below).words().stream().map(PdfWords::money).filter(Objects::nonNull)
                            .min(Comparator.comparingDouble(v -> apart(v, x, end))).orElse(null);
                    if (nearest == null || apart(nearest, x, end) > 60) continue;
                    out.add(nearest);
                    break;
                }
            }
        }
        return out;
    }

    private static double apart(Money m, double x, double end) {
        return Math.abs((m.x() + m.end()) / 2 - (x + end) / 2);
    }

    // ------------------------------------------------------------------ words

    private static final Pattern REFERENCE = Pattern.compile("(?=.*\\d)[A-Za-z0-9]{10,}");

    private static String describe(List<String> text) {
        List<String> words = new ArrayList<>(List.of(String.join(" ", text).strip().split("\\s+")));
        // A second date (posted, or value date) and bare references say nothing about who was paid.
        words.removeIf(w -> w.matches("\\d{1,2}[/.-](\\d{1,2}|[A-Za-z]{3})[/.-]\\d{2,4}|[|•·-]+") || REFERENCE.matcher(w).matches());
        while (words.size() > 3 && words.get(0).matches("\\d{1,2}") && words.get(1).matches("(?i)" + MONTHS)) {
            words.subList(0, words.get(2).matches("\\d{2}|20\\d\\d") ? 3 : 2).clear();
        }
        String s = String.join(" ", words).strip();
        if (s.length() > 200) s = s.substring(0, 200).strip();
        return s.isEmpty() ? "Payment" : s;
    }

    private static final String MONTHS = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*";
    private static final Pattern NUMERIC = Pattern.compile("(\\d{1,2})[/.-](\\d{1,2})(?:[/.-](\\d{4}|\\d\\d))?");
    private static final Pattern ISO = Pattern.compile("(20\\d\\d)-(\\d\\d)-(\\d\\d)");
    private static final Pattern NAMED = Pattern.compile("(?i)(\\d{1,2})(?:st|nd|rd|th)?[ -]?" + MONTHS + "\\.?(?:[ ,'-]{1,2}(20\\d\\d|\\d\\d))?");
    private static final Pattern NAMED_FIRST = Pattern.compile("(?i)" + MONTHS + "\\.? (\\d{1,2})(?:st|nd|rd|th)?(?:,? (20\\d\\d))?");

    private record Dated(LocalDate date, int words, boolean year) {}

    /** The date that starts at a word, taking as many words as it can. end: the statement's last full date, for years left out. */
    private static Dated dateAt(List<Word> words, int at, LocalDate end, LocalDate today) {
        for (int n = Math.min(3, words.size() - at); n > 0; n--) {
            String s = String.join(" ", words.subList(at, at + n).stream().map(Word::text).toList());
            int year = 0, month, day;
            Matcher m;
            if ((m = ISO.matcher(s)).matches()) {
                year = Integer.parseInt(m.group(1));
                month = Integer.parseInt(m.group(2));
                day = Integer.parseInt(m.group(3));
            } else if ((m = NUMERIC.matcher(s)).matches()) {
                // "12.50" is an amount far more often than the 12th of a month that does not exist.
                if (m.group(3) == null && s.contains(".")) continue;
                day = Integer.parseInt(m.group(1));
                month = Integer.parseInt(m.group(2));
                year = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
            } else if ((m = NAMED.matcher(s)).matches()) {
                day = Integer.parseInt(m.group(1));
                month = month(m.group(2));
                year = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
            } else if ((m = NAMED_FIRST.matcher(s)).matches()) {
                day = Integer.parseInt(m.group(2));
                month = month(m.group(1));
                year = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
            } else continue;
            boolean printed = year > 0;
            if (year > 0 && year < 100) year += 2000;
            try {
                if (!printed) {
                    if (end == null) continue;
                    LocalDate d = LocalDate.of(end.getYear(), month, day);
                    return new Dated(d.isAfter(end.plusDays(3)) ? LocalDate.of(end.getYear() - 1, month, day) : d, n, false);
                }
                LocalDate d = LocalDate.of(year, month, day);
                if (d.getYear() >= 2000 && !d.isAfter(today.plusDays(2))) return new Dated(d, n, true);
            } catch (DateTimeException notADate) {
                // try fewer words
            }
        }
        return null;
    }

    private static int month(String name) {
        return "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(name.toLowerCase(Locale.ROOT).substring(0, 3)) / 3 + 1;
    }

    /** The latest date printed with its year, which ends the period of a statement that leaves years out. */
    private static LocalDate lastFullDate(List<Row> rows, LocalDate today) {
        LocalDate last = null;
        for (Row row : rows)
            for (int w = 0; w < row.words().size(); w++) {
                Dated d = dateAt(row.words(), w, null, today);
                if (d != null && d.year() && (last == null || d.date().isAfter(last))) last = d.date();
            }
        return last;
    }

    // ------------------------------------------------------------------ whose statement

    /** The text around the payments: a shop's name or web address inside one must not name the bank. */
    private static String outside(List<Row> rows, List<Seen> seen, int start) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < start; i++) out.append(rows.get(i).text()).append('\n');
        boolean inside = false;
        int since = 0;
        for (Seen s : seen) {
            if (s.skip()) inside = false;
            if (s.date() != null && !s.skip()) {
                inside = true;
                since = 0;
            }
            if (!inside || ++since > 5) out.append(s.row().text()).append('\n');
        }
        return out.toString();
    }

    /** The web address named most often, without its ending; "" when there is none. */
    public static String site(String text) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Matcher m = SITE.matcher(text); m.find();) counts.merge(m.group(1).toLowerCase(Locale.ROOT), 1, Integer::sum);
        // Regulators and card schemes are on many banks' statements.
        counts.keySet().removeIf(s -> s.matches("fscs|fca|visa|mastercard|financial-ombudsman|gov|rbi|google|apple"));
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
    }

    static String bank(String text, String site) {
        String best = "";
        int at = Integer.MAX_VALUE;
        for (String bank : BANKS) {
            Matcher m = Pattern.compile("(?i)(?<!\\p{L})" + Pattern.quote(bank) + "(?!\\p{L})").matcher(text);
            if (m.find() && m.start() < at) {
                at = m.start();
                best = bank;
            }
        }
        if (!best.isEmpty() || site.isEmpty()) return best;
        for (String bank : BANKS)
            if (site.replace("-", "").contains(bank.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", ""))) return bank;
        return Store.mask(Character.toUpperCase(site.charAt(0)) + site.substring(1));
    }

    private static final Pattern NAMED_BANK = Pattern.compile("(?m)^\\W*((?:[A-Z][\\p{L}&'-]+ ){1,3}(?:Bank|BANK|Building Society|BUILDING SOCIETY|Credit Union|CREDIT UNION))\\b");

    /** A bank not in the list that prints no web address: a line above the payments that starts with its name. */
    private static String named(List<Row> rows, int start) {
        Matcher m = NAMED_BANK.matcher(String.join("\n", rows.stream().limit(Math.min(start, 15)).map(Row::text).toList()));
        while (m.find())
            if (!m.group(1).matches("(?i)(your|the|this|our|my|any|another|dear|to|from|with|by) .*")) return Store.mask(m.group(1));
        return "";
    }
}
