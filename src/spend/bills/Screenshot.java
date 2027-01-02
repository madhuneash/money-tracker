package spend.bills;

import spend.money.*;
import spend.statements.*;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a gift card screenshot on this machine. Only the shop and the amounts are kept: the image
 * is deleted at once, and card numbers and PINs are never stored or returned.
 */
public final class Screenshot {
    private static final Map<String, String> SHOPS = new LinkedHashMap<>();

    static {
        for (String shop : List.of("Tesco", "Iceland", "Argos", "Currys", "Amazon", "Asda", "Sainsbury's",
                "Morrisons", "Waitrose", "Lidl", "Aldi", "John Lewis", "Marks & Spencer", "M&S", "IKEA", "B&Q",
                "Boots", "Primark", "Costa", "Deliveroo", "B&M"))
            SHOPS.put(shop.toLowerCase(Locale.UK).replace("'s", ""), shop);
    }

    /**
     * A pound sign and amount. The Windows reader often reads the sign as E or f, a zero as the
     * letter O and a one as I or l, so "£100.00" can arrive as "EIOO.OO".
     */
    private static final Pattern AMOUNT = Pattern.compile("(?<![\\p{L}\\p{N}])[£₤Ef]\\s?"
            + "([\\dIl][\\dOoIl]{0,3}(?:,[\\dOoIl]{3})?(?:\\.[\\dOoIl]{2})?)(?![\\p{L}\\p{N}])");

    /** One line of text and where it sits on the image. */
    public record Line(int y, int x, String text) {}

    /** One card in a "purchase history" list. The reference is the order number, not the card number. */
    public record Entry(LocalDate date, String shop, long pence, String ref) {}

    /** The reader sometimes puts a space inside a number, as in "18/1 1/2025". */
    private static final Pattern DATE = Pattern.compile(
            "(?<!\\d)(\\d ?\\d?) ?/ ?(\\d ?\\d?) ?/ ?(20\\d\\d)(?!\\d)");
    private static final Pattern REF = Pattern.compile("\\b[I1l]OC-?\\s?([\\dOo]{4,6})-\\s?([\\dOo]{6,10})\\b");

    /**
     * A list has one date per card. The shop is beside the date; the value and order number are on
     * the row underneath, before the next date.
     */
    public static List<Entry> entries(List<Line> lines) {
        List<Line> dates = lines.stream().filter(l -> DATE.matcher(l.text()).find())
                .sorted(Comparator.comparingInt(Line::y)).toList();
        List<Entry> out = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            Line date = dates.get(i);
            // Half the gap between cards decides what still belongs to this one.
            int gap = dates.size() > 1
                    ? (dates.get(dates.size() - 1).y() - dates.get(0).y()) / (dates.size() - 1) : 400;
            int above = date.y() - gap / 4, below = i + 1 < dates.size() ? dates.get(i + 1).y() - gap / 4
                    : date.y() + gap * 3 / 4;
            List<Line> card = lines.stream().filter(l -> l.y() >= above && l.y() < below)
                    .sorted(Comparator.comparingInt(Line::y).thenComparingInt(Line::x)).toList();
            String all = String.join("\n", card.stream().map(Line::text).toList());
            Map<String, Object> found = details(all);
            List<?> amounts = (List<?>) found.get("amounts");
            Matcher d = DATE.matcher(date.text());
            if (!d.find()) continue;
            Matcher ref = REF.matcher(all);
            try {
                out.add(new Entry(LocalDate.of(Integer.parseInt(d.group(3)),
                        Integer.parseInt(d.group(2).replace(" ", "")),
                        Integer.parseInt(d.group(1).replace(" ", ""))),(String) found.get("shop"), amounts.isEmpty() ? 0 : (Long) amounts.get(0),
                        ref.find() ? ("IOC-" + ref.group(1) + "-" + ref.group(2)).replace('O', '0')
                                .replace('o', '0').replace("I0C", "IOC") : ""));
            } catch (DateTimeException ignored) {
                // not a real date
            }
        }
        return out;
    }

    private static String alike(String s) {
        return s.replace('i', 'l').replace('1', 'l');
    }

    public static Map<String, Object> details(String text) {
        // I, l and 1 look alike in print, so "lceland" is Iceland.
        String lower = alike(text.toLowerCase(Locale.UK));
        // The name nearest the top wins.
        String shop = "";
        int at = Integer.MAX_VALUE;
        for (var e : SHOPS.entrySet()) {
            Matcher found = Pattern.compile("(?<![\\p{L}])" + Pattern.quote(alike(e.getKey())) + "(?![\\p{L}])")
                    .matcher(lower);
            if (found.find() && found.start() < at) {
                at = found.start();
                shop = e.getValue();
            }
        }
        TreeSet<Long> amounts = new TreeSet<>(Comparator.reverseOrder());
        // A leading 1 is sometimes read apart from the rest: "El 00.00" is £100.00.
        Matcher m = AMOUNT.matcher(text.replaceAll(
                "(?<![\\p{L}\\p{N}])([£₤Ef])\\s?([1Il]) (?=[\\dOo]{1,2}(?:\\.[\\dOo]{2})?(?![\\p{L}\\p{N}]))", "$1$2"));
        while (m.find()) {
            String figure = m.group(1);
            // Letters alone, such as the end of an ordinary word, are not an amount.
            if (!figure.matches(".*(\\d|\\.|OO).*")) continue;
            long pence = Csv.pence(figure.replace('O', '0').replace('o', '0').replace('I', '1').replace('l', '1'));
            if (pence >= 100 && pence <= 200_000) amounts.add(pence);
        }
        return Store.map("shop", shop, "amounts", new ArrayList<>(amounts));
    }

    /** The text of the whole image, plus each card if it is a purchase history list. */
    public static Map<String, Object> read(byte[] image) throws IOException {
        boolean png = image.length > 8 && image[0] == (byte) 0x89 && image[1] == 'P';
        boolean jpeg = image.length > 8 && image[0] == (byte) 0xFF && image[1] == (byte) 0xD8;
        if (!png && !jpeg) throw new IllegalArgumentException("Choose a PNG or JPEG screenshot.");
        byte[] cleaned = prepared(image); // also refuses images that are broken or too large
        // Each version of the image is better at some things, so both are read and combined.
        List<Line> asSent = lines(text(image, png ? ".png" : ".jpg")), black = lines(text(cleaned, ".png"));
        List<Entry> first = entries(asSent), second = entries(black);
        List<Entry> found = first.size() >= second.size() ? merge(first, second) : merge(second, first);
        Map<String, Object> out = details(String.join("\n",
                java.util.stream.Stream.concat(asSent.stream(), black.stream()).map(Line::text).toList()));
        out.put("entries", found.stream().map(e -> Store.map("date", e.date().toString(),
                "shop", e.shop(), "pence", e.pence(), "ref", e.ref())).toList());
        return out;
    }

    /** One reading of a picture: its lines, and each word with its place. */
    public record Reading(List<Line> lines, List<PdfWords.Box> words) {}

    /** The lines of any PNG or JPEG, with their positions. */
    public static List<Line> linesOf(byte[] image) throws IOException {
        return reading(image).lines();
    }

    public static Reading reading(byte[] image) throws IOException {
        boolean png = image.length > 8 && image[0] == (byte) 0x89 && image[1] == 'P';
        boolean jpeg = image.length > 8 && image[0] == (byte) 0xFF && image[1] == (byte) 0xD8;
        if (!png && !jpeg) throw new IllegalArgumentException("Choose a PNG or JPEG photo.");
        prepared(image); // refuses images that are broken or too large
        String output = text(image, png ? ".png" : ".jpg");
        List<PdfWords.Box> words = new ArrayList<>();
        for (String row : output.split("\\R")) {
            String[] part = row.split("\t", 6);
            if (part.length == 6 && part[0].equals("W")) words.add(new PdfWords.Box(Integer.parseInt(part[1]), Integer.parseInt(part[2]),
                    Integer.parseInt(part[3]), Integer.parseInt(part[4]), part[5]));
        }
        return new Reading(lines(output), words);
    }

    /**
     * Reads part of the image, from a fraction of its width to the right edge, at another size.
     * Positions are given back in the original image's pixels.
     */
    public static List<Line> linesOf(BufferedImage image, double from, double scale) throws IOException {
        int left = (int) (image.getWidth() * from), width = image.getWidth() - left;
        scale = Math.min(scale, 9000.0 / Math.max(width, image.getHeight()));
        BufferedImage out = new BufferedImage((int) (width * scale), (int) (image.getHeight() * scale),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(image.getSubimage(left, 0, width, image.getHeight()), 0, 0, out.getWidth(), out.getHeight(),
                Color.WHITE, null);
        g.dispose();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(out, "png", bytes);
        List<Line> found = new ArrayList<>();
        for (Line l : lines(text(bytes.toByteArray(), ".png")))
            found.add(new Line((int) Math.round(l.y() / scale), left + (int) Math.round(l.x() / scale), l.text()));
        return found;
    }

    private static List<Line> lines(String output) {
        List<Line> lines = new ArrayList<>();
        for (String row : output.split("\\R")) {
            String[] part = row.split("\t", 3);
            if (part.length == 3 && !part[0].equals("W")) lines.add(new Line(Integer.parseInt(part[0]), Integer.parseInt(part[1]), zeros(part[2])));
        }
        return lines;
    }

    private static final java.util.regex.Pattern PRICE_ZEROS = java.util.regex.Pattern.compile("(?<=\\d[.,])[\\dOo\u00d8\u00f8e]{2}(?=\\s*[A-D*]?$)"),
            DATE_ZEROS = java.util.regex.Pattern.compile("\\b\\d{1,2}[/.-]\\d{1,2}[/.-][\\dOo\u00d8\u00f8e]{2,4}(?!\\w)");

    /** A zero with a line through it is read as a letter, as in "6.\u00d8e" for 6.00 and "31/12/2e26". */
    static String zeros(String text) {
        for (var p : List.of(PRICE_ZEROS, DATE_ZEROS))
            text = p.matcher(text).replaceAll(m -> m.group().replaceAll("[Oo\u00d8\u00f8e]", "0"));
        return text;
    }

    /** Fills the gaps in one reading from the other. Cards pair up by date, in the order listed. */
    public static List<Entry> merge(List<Entry> main, List<Entry> other) {
        List<Entry> spare = new ArrayList<>(other), out = new ArrayList<>();
        for (Entry a : main) {
            Entry b = spare.stream().filter(e -> e.date().equals(a.date())
                    && (a.ref().isEmpty() || e.ref().isEmpty() || a.ref().equals(e.ref()))).findFirst().orElse(null);
            if (b == null) {
                out.add(a);
                continue;
            }
            spare.remove(b);
            out.add(new Entry(a.date(), a.shop().isEmpty() ? b.shop() : a.shop(),
                    a.pence() == 0 ? b.pence() : a.pence(), a.ref().isEmpty() ? b.ref() : a.ref()));
        }
        return out;
    }

    /**
     * Phone screenshots are often light text on dark. The reader does best when those are turned
     * into pure black on white; very small images are also enlarged. Others are left alone.
     */
    private static byte[] prepared(byte[] image) throws IOException {
        BufferedImage in = ImageIO.read(new ByteArrayInputStream(image));
        if (in == null) throw new IllegalArgumentException("That image could not be opened.");
        // The Windows reader refuses images with a side over 10,000 pixels.
        if (Math.max(in.getWidth(), in.getHeight()) > 9000) throw new IllegalArgumentException("That image is too large.");
        int scale = in.getWidth() < 500 ? 2 : 1;
        BufferedImage out = new BufferedImage(in.getWidth() * scale, in.getHeight() * scale, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(in, 0, 0, out.getWidth(), out.getHeight(), Color.WHITE, null);
        g.dispose();

        long sum = 0;
        for (int y = 0; y < out.getHeight(); y++)
            for (int x = 0; x < out.getWidth(); x++) sum += brightness(out.getRGB(x, y));
        if (sum / ((long) out.getWidth() * out.getHeight()) < 128)
            for (int y = 0; y < out.getHeight(); y++)
                for (int x = 0; x < out.getWidth(); x++)
                    out.setRGB(x, y, brightness(out.getRGB(x, y)) > 100 ? 0x000000 : 0xFFFFFF);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(out, "png", bytes);
        return bytes.toByteArray();
    }

    private static int brightness(int rgb) {
        return (((rgb >> 16) & 255) + ((rgb >> 8) & 255) + (rgb & 255)) / 3;
    }

    private static String text(byte[] image, String extension) throws IOException {
        Path dir = Files.createTempDirectory("money-ocr");
        Path picture = dir.resolve("shot" + extension), script = dir.resolve("ocr.ps1"), out = dir.resolve("out.txt");
        try {
            Files.write(picture, image);
            try (InputStream in = Screenshot.class.getResourceAsStream("/web/ocr.ps1")) {
                Files.write(script, in.readAllBytes());
            }
            ProcessBuilder builder = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                    "-ExecutionPolicy", "Bypass", "-File", script.toString())
                    .redirectOutput(out.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("OCR_FILE", picture.toString());
            Process process = builder.start();
            if (!process.waitFor(45, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                throw new IllegalArgumentException("Reading the screenshot took too long.");
            }
            if (process.exitValue() != 0)
                throw new IllegalArgumentException("Windows could not read text from that image.");
            return Files.readString(out, StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted.");
        } finally {
            Files.deleteIfExists(picture);
            Files.deleteIfExists(script);
            Files.deleteIfExists(out);
            Files.deleteIfExists(dir);
        }
    }
}
