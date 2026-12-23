package spend.statements;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A PDF as rows of words that know where they sit on the page. Plain text loses the columns of a table;
 * AnyStatement and Invoice need them. Everything is read in memory.
 */
public final class PdfWords {
    /** A word and where it starts and ends across the page, in points. */
    public record Word(double x, double end, String text) {}

    /** The words printed at one height, left to right. */
    public record Row(int page, double y, List<Word> words) {
        public String text() {
            return String.join(" ", words.stream().map(Word::text).toList());
        }
    }

    private record Glyph(int page, double x, double end, double y, double height, String text) {}

    /** A word read from a picture, in the picture's own dots. */
    public record Box(double x, double end, double top, double bottom, String text) {
        double middle() {
            return (top + bottom) / 2;
        }
    }

    /** A price as a picture reader gives it: £ read as E, 1 as l, 0 as o. */
    private static final Pattern READ_PRICE = Pattern.compile("([-+−–]?)([£EF]?)([\\dOolI][\\dOolI,]*)[.,]([\\dOolI]{2})");
    /** The front of a price read apart from the rest of it: "E" of "E 3.74", or "El" of "El 2.99", which is £12.99. */
    private static final Pattern PRICE_FRONT = Pattern.compile("[-+−–]?[£EF][1lI]?");

    /** Words read from a picture as rows, on a page 600 points wide like any other. */
    public static List<Row> placed(List<Box> boxes) {
        if (boxes.isEmpty()) return List.of();
        double scale = 600 / Math.max(1, boxes.stream().mapToDouble(Box::end).max().orElse(600));
        double[] tall = boxes.stream().mapToDouble(b -> b.bottom() - b.top()).sorted().toArray();
        double near = tall[tall.length / 2] * 0.55;
        List<List<Box>> lines = new ArrayList<>();
        for (Box b : boxes.stream().sorted(Comparator.comparingDouble(Box::middle)).toList()) {
            if (lines.isEmpty() || b.middle() - lines.getLast().stream().mapToDouble(Box::middle).average().orElse(0) > near) lines.add(new ArrayList<>());
            lines.getLast().add(b);
        }
        return lines.stream().map(line -> new Row(1, line.getFirst().middle() * scale, repaired(line.stream().sorted(Comparator.comparingDouble(Box::x))
                .map(b -> new Word(b.x() * scale, b.end() * scale, b.text())).toList()))).toList();
    }

    /**
     * The ways a photo of a page may be laid out, likeliest first: as it stands, levelled, and levelled with what is
     * printed side by side (an order beside its summary) read one after the other. The figures decide which is right.
     */
    public static List<List<Row>> views(List<Box> boxes) {
        List<Box> levelled = level(boxes);
        List<List<Row>> out = new ArrayList<>(List.of(placed(boxes), placed(levelled)));
        for (double at : gutters(boxes)) {
            // Each side by its own slope, or by the whole page's where a side has too few words to tell.
            out.add(sides(level(side(boxes, at, true)), level(side(boxes, at, false))));
            out.add(sides(side(levelled, at, true), side(levelled, at, false)));
        }
        return out;
    }

    private static List<Box> side(List<Box> boxes, double at, boolean left) {
        return boxes.stream().filter(b -> (b.x() + b.end()) / 2 < at == left).toList();
    }

    private static List<Row> sides(List<Box> left, List<Box> right) {
        double down = left.stream().mapToDouble(Box::bottom).max().orElse(0) - right.stream().mapToDouble(Box::top).min().orElse(0) + 100;
        List<Box> all = new ArrayList<>(left);
        for (Box b : right) all.add(new Box(b.x(), b.end(), b.top() + down, b.bottom() + down, b.text()));
        return placed(all);
    }

    private static double height(List<Box> boxes) {
        double[] tall = boxes.stream().mapToDouble(b -> b.bottom() - b.top()).sorted().toArray();
        return Math.max(1, tall[tall.length / 2]);
    }

    /**
     * Turned by the slope that puts most words level with the one before them, up to about three degrees. Taken at an
     * angle, a page slopes one way at its top and the other at its foot, so the slope may change down the page.
     */
    private static List<Box> level(List<Box> boxes) {
        if (boxes.size() < 2) return boxes;
        double top = boxes.stream().mapToDouble(Box::middle).min().orElse(0), tall = boxes.stream().mapToDouble(Box::middle).max().orElse(0) - top;
        double slope = steepest(boxes, 0, 0, 0, top, tall), turn = 0;
        if (tall > 0 && boxes.size() <= 600)
            for (int pass = 0; pass < 2; pass++) {
                turn = steepest(boxes, slope, turn, 1, top, tall);
                slope = steepest(boxes, slope, turn, 0, top, tall);
            }
        double s = slope, t = turn;
        return boxes.stream().map(b -> {
            double down = lean(b, s, t, top, tall) * b.x();
            return new Box(b.x(), b.end(), b.top() - down, b.bottom() - down, b.text());
        }).toList();
    }

    private static double lean(Box b, double slope, double turn, double top, double tall) {
        return tall <= 0 ? slope : slope + turn * ((b.middle() - top) / tall - 0.5);
    }

    /** The best slope for the turn given or, with [which] 1, the best turn for the slope given. The least that will do. */
    private static double steepest(List<Box> boxes, double slope, double turn, int which, double top, double tall) {
        double near = height(boxes) * 0.55, reach = height(boxes) * 15, best = Double.MAX_VALUE, found = 0;
        double[] y = new double[boxes.size()];
        for (int step = 0; step <= 48; step++) {
            double tried = (step % 2 == 0 ? 1 : -1) * ((step + 1) / 2) * (which == 0 ? 0.0025 : 0.005), cost = 0;
            for (int i = 0; i < y.length; i++) {
                Box b = boxes.get(i);
                y[i] = b.middle() - lean(b, which == 0 ? tried : slope, which == 0 ? turn : tried, top, tall) * b.x();
            }
            for (int i = 0; i < y.length; i++) {
                // Only words nearby: a price far to the right could as well belong to the line above or below.
                double off = near, x = boxes.get(i).x() + 2;
                for (int j = 0; j < y.length; j++) if (boxes.get(j).end() <= x && x - boxes.get(j).end() < reach) off = Math.min(off, Math.abs(y[i] - y[j]));
                cost += off;
            }
            if (cost < best - 1e-6) {
                best = cost;
                found = tried;
            }
        }
        return found;
    }

    /**
     * The middles of the widest blank strips running down the page, which at most one stray word crosses. In a photo of
     * a screen the browser's own tabs and bookmarks run right across, so there a few words more are allowed as well.
     */
    private static List<Double> gutters(List<Box> boxes) {
        if (boxes.size() < 6 || boxes.size() > 2000) return List.of();
        List<Double> out = new ArrayList<>(gutters(boxes, 1));
        if (boxes.size() >= 60) for (double at : gutters(boxes, Math.min(5, boxes.size() / 30)))
            if (out.stream().noneMatch(o -> Math.abs(o - at) < height(boxes))) out.add(at);
        return out;
    }

    private static List<Double> gutters(List<Box> boxes, int stray) {
        record Strip(double from, double to) {}
        List<Strip> strips = new ArrayList<>();
        double[] ends = boxes.stream().mapToDouble(Box::end).sorted().toArray();
        for (double from : ends) {
            // Up to the first word too many that is over this point or starts after it.
            double[] next = boxes.stream().filter(b -> b.end() > from).mapToDouble(b -> Math.max(from, b.x())).sorted().toArray();
            if (next.length >= stray + 2 && next[stray] - from > height(boxes) * 1.5) strips.add(new Strip(from, next[stray]));
        }
        strips.sort(Comparator.comparingDouble(s -> s.from() - s.to()));
        List<Strip> out = new ArrayList<>();
        for (Strip s : strips)
            if (out.size() < 4 && out.stream().noneMatch(o -> s.from() < o.to() && o.from() < s.to())) out.add(s);
        return out.stream().map(s -> (s.from() + s.to()) / 2).toList();
    }

    private static List<Word> repaired(List<Word> words) {
        List<Word> out = new ArrayList<>();
        for (Word w : words) {
            Word before = out.isEmpty() ? null : out.getLast();
            Matcher m = READ_PRICE.matcher(w.text());
            if (before != null && m.matches() && m.group(1).isEmpty() && m.group(2).isEmpty() && w.x() - before.end() < 9
                    && PRICE_FRONT.matcher(before.text()).matches()) {
                out.removeLast();
                w = new Word(before.x(), w.end(), before.text() + w.text());
                m = READ_PRICE.matcher(w.text());
            }
            if (m.matches() && w.text().chars().anyMatch(Character::isDigit))
                w = new Word(w.x(), w.end(), m.group(1).replace('–', '-') + "£" + (m.group(3) + "." + m.group(4)).replaceAll("[Oo]", "0").replaceAll("[lI]", "1"));
            out.add(w);
        }
        return out;
    }

    private static final int MAX_PAGES = 200, MAX_GLYPHS = 1_000_000;

    private PdfWords() {}

    public static List<Row> read(byte[] pdf, String password) {
        List<Glyph> glyphs = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf, password == null ? "" : password)) {
            if (document.getNumberOfPages() > MAX_PAGES)
                throw new IllegalArgumentException("This PDF has more than " + MAX_PAGES + " pages.");
            PDFTextStripper stripper = new PDFTextStripper() {
                @Override
                protected void writeString(String chunk, List<TextPosition> at) {
                    for (TextPosition p : at) {
                        if (p.getUnicode() == null || p.getUnicode().isBlank()) continue;
                        if (glyphs.size() >= MAX_GLYPHS) throw new IllegalArgumentException("This PDF is too long.");
                        glyphs.add(new Glyph(getCurrentPageNo(), p.getXDirAdj(), p.getXDirAdj() + p.getWidthDirAdj(),
                                p.getYDirAdj(), Math.max(4, p.getHeightDir()), p.getUnicode()));
                    }
                }
            };
            stripper.setSortByPosition(true);
            stripper.getText(document);
        } catch (InvalidPasswordException e) {
            throw new PdfText.NeedsPassword(password != null && !password.isEmpty());
        } catch (IOException e) {
            throw new IllegalArgumentException("This file is empty or is not a readable PDF.");
        }
        glyphs.sort(Comparator.comparingInt(Glyph::page).thenComparingDouble(Glyph::y));
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < glyphs.size(); ) {
            Glyph first = glyphs.get(i);
            int end = i;
            while (end < glyphs.size() && glyphs.get(end).page() == first.page()
                    && glyphs.get(end).y() - first.y() < first.height() * 0.6) end++;
            List<Glyph> line = new ArrayList<>(glyphs.subList(i, end));
            line.sort(Comparator.comparingDouble(Glyph::x));
            rows.add(new Row(first.page(), first.y(), words(line)));
            i = end;
        }
        return rows;
    }

    private static List<Word> words(List<Glyph> line) {
        List<Word> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        double x = 0, end = 0;
        for (Glyph g : line) {
            // A capital's height is about 0.7 of the type size, and a space about a quarter of the size.
            if (!text.isEmpty() && g.x() - end > g.height() * 0.22) {
                out.add(new Word(x, end, text.toString()));
                text.setLength(0);
            }
            if (text.isEmpty()) x = g.x();
            text.append(g.text());
            end = Math.max(text.length() == g.text().length() ? 0 : end, g.end());
        }
        if (!text.isEmpty()) out.add(new Word(x, end, text.toString()));
        return out;
    }

    /**
     * Rows from text laid out with spaces, each character six points wide and each line twelve high, so the
     * tests on the laptop and the phone can share readable samples. A form feed starts a page.
     */
    public static List<Row> laidOut(String text) {
        List<Row> rows = new ArrayList<>();
        int page = 1, y = 0;
        for (String line : text.split("\r?\n")) {
            if (line.startsWith("\f")) {
                page++;
                y = 0;
                line = line.substring(1);
            }
            y += 12;
            List<Word> words = new ArrayList<>();
            for (Matcher m = Pattern.compile("\\S+").matcher(line); m.find();)
                words.add(new Word(m.start() * 6, m.end() * 6, m.group()));
            if (!words.isEmpty()) rows.add(new Row(page, y, words));
        }
        return rows;
    }

    // ------------------------------------------------------------------ money

    /** An amount with pence: "1,234.56", "£12.00", "-5.00", "(5.00)", "+7.10", "12.00CR", "1.234,56", "12.00-". */
    private static final Pattern MONEY = Pattern.compile(
            "(?i)([-+−(])?(?:£|€|\\$|₹|rs\\.?|inr|gbp)?([-+−])?(\\d[\\d,]*\\.\\d\\d|\\d{1,3}(?:\\.\\d{3})*,\\d\\d)(\\))?(-|cr|dr|c|d)?");

    /** An amount on the page. sign: -1 or 1 when printed (a minus, brackets, Dr or Cr), otherwise 0. */
    public record Money(double x, double end, long pence, int sign) {
        public long signed() {
            return sign < 0 ? -pence : pence;
        }
    }

    /** The amount this word holds, or null. */
    public static Money money(Word w) {
        Matcher m = MONEY.matcher(w.text());
        if (!m.matches()) return null;
        String digits = m.group(3);
        // "12,99" and "1.234,56" are how much of Europe writes amounts.
        digits = digits.charAt(digits.length() - 3) == ',' ? digits.replace(".", "").replace(',', '.') : digits.replace(",", "");
        if (digits.length() > 14) return null;
        String before = (m.group(1) == null ? "" : m.group(1)) + (m.group(2) == null ? "" : m.group(2));
        String after = m.group(5) == null ? "" : m.group(5).toLowerCase(java.util.Locale.ROOT);
        int sign = before.matches(".*[-−(].*") || after.startsWith("d") || after.equals("-") ? -1
                : before.contains("+") || after.startsWith("c") ? 1 : 0;
        return new Money(w.x(), w.end(), new java.math.BigDecimal(digits).movePointRight(2).longValueExact(), sign);
    }

    /**
     * The row with an amount's loose parts joined to it: "£ 12.00", "- 12.00" and "12.00 Dr" become one word.
     */
    public static List<Word> joined(List<Word> words) {
        List<Word> out = new ArrayList<>();
        for (Word w : words) {
            Word last = out.isEmpty() ? null : out.getLast();
            if (last != null && w.x() - last.end() < 9) {
                boolean suffix = w.text().matches("(?i)cr|dr|d") && money(last) != null && money(last).sign() == 0;
                boolean prefix = last.text().matches("(?i)[-+−]|[-+−]?(£|€|\\$|₹|rs\\.?|inr|gbp)") && money(w) != null;
                if (suffix || prefix) {
                    out.set(out.size() - 1, new Word(last.x(), w.end(), last.text() + w.text()));
                    continue;
                }
            }
            out.add(w);
        }
        return out;
    }
}
