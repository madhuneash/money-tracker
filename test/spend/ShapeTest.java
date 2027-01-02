package spend;

import com.sun.net.httpserver.HttpServer;
import spend.assistant.Models;
import spend.money.*;
import spend.statements.*;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.IntStream;

/**
 * Statements the app cannot make out alone, worked out by a pretend model on this computer: what it is shown, that only
 * the statement's own figures let anything in, and that a kind is asked about once. Every name and figure is invented.
 */
public class ShapeTest {
    /** A row number before the date, and a German bank's words and amounts. */
    static final String NUMBERED = """
            Musterbank Beispielstadt                       www.musterbank.com
            Kontoinhaber ERIKA BEISPIEL                    Konto 12345678
            Anfangssaldo                                                1.000,00
            Nr   Buchung      Text                         Betrag       Saldo
            1    03.11.2026   SUPERMARKT HAUPTSTRASSE      -45,50       954,50
            2    09.11.2026   GEHALT MUSTER GMBH           +2.000,00    2.954,50
            3    17.11.2026   MIETE                        -800,00      2.154,50
            Endsaldo                                                    2.154,50
            """;
    /** Month first, no balance column, and its own names for the balances. */
    static final String MONTH_FIRST = """
            Pretend Valley Bank                          www.pretendvalley.com
            Funds held at start           500.00
            Funds held at finish          431.25
            Posted on    What                        Sum
            11/03/2026   CORNER STORE                -18.75
            11/16/2026   BOOKS                       -75.00
            11/30/2026   FROM A FRIEND               +25.00
            """;
    /** Dates run together and amounts with no pence. */
    static final String WHOLE = """
            Invented Savings House                       www.inventedsavings.com
            Funds held at start           50,000
            Day          What                        Sum         Left
            20261103     GROCER 24                   -1,500      48,500
            20261109     WAGES                       +30,000     78,500
            20261120     SHOES                       -2,500      76,000
            Funds held at finish          76,000
            """;
    /** Spaces in the thousands. */
    static final String SPACES = """
            Banque Inventee                              www.banqueinventee.com
            Ancien solde                                                 2 000,00
            Jour         Libelle                     Montant     Solde
            2026/11/03   BOULANGERIE                 -12,40      1 987,60
            2026/11/12   VIREMENT                    +1 500,00   3 487,60
            2026/11/25   LOYER                       -950,00     2 537,60
            Nouveau solde                                                2 537,60
            """;

    static Map<String, Object> form(int word, String order, String amounts, List<Long> opening, List<Long> closing, Long... skip) {
        return Store.map("date_word", (long) word, "date_order", order, "amounts", amounts, "opening_lines", opening, "closing_lines", closing, "not_payment_lines", List.of(skip));
    }

    /** The same with a dated line among the payments that is none, which no sum explains: only a model can say so. */
    static String hard(String text) {
        List<String> lines = new ArrayList<>(text.lines().toList());
        int second = IntStream.range(0, lines.size()).filter(i -> lines.get(i).matches("(\\d +)?(\\d{8}|\\d+[./]\\d+[./]\\d+) .*")).skip(1).findFirst().orElseThrow();
        String line = lines.get(second), date = line.replaceAll("^((?:\\d +)?\\S+ +).*", "$1");
        // Under the payments' own column, where it looks like one more of them.
        var amount = java.util.regex.Pattern.compile(" [-+][\\d., ]*\\d").matcher(line);
        if (!amount.find()) throw new IllegalArgumentException(line);
        String figure = text.equals(WHOLE) ? "999" : text.equals(MONTH_FIRST) ? "9.99" : "9,99";
        int end = text.equals(SPACES) ? line.indexOf(",00") + 3 : line.indexOf(' ', amount.start() + 1) < 0 ? line.length() : line.indexOf(' ', amount.start() + 1);
        lines.add(second + 1, date + "PROVISIONAL" + " ".repeat(end - date.length() - 11 - figure.length()) + figure);
        return String.join("\n", lines) + "\n";
    }

    static final List<String> EASY = List.of(NUMBERED, MONTH_FIRST, WHOLE, SPACES);
    static final Map<String, Map<String, Object>> FORMS = new LinkedHashMap<>();
    static {
        FORMS.put(hard(NUMBERED), form(1, "day_month_year", "plain", List.of(3L), List.of(9L), 7L));
        FORMS.put(hard(MONTH_FIRST), form(0, "month_day_year", "plain", List.of(2L), List.of(3L), 7L));
        FORMS.put(hard(WHOLE), form(0, "year_month_day", "whole", List.of(2L), List.of(8L), 6L));
        FORMS.put(hard(SPACES), form(0, "year_month_day", "spaces", List.of(2L), List.of(8L), 6L));
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("model")) {
            model();
            return;
        }
        TestKit t = new TestKit("ShapeTest");
        try {
            reading(t);
            refusing(t);
            live(t);
        } catch (Exception e) {
            e.printStackTrace();
            t.eq("no exception", e.toString(), "suite ran to the end");
        }
        System.exit(t.finish());
    }

    /** The same statements with the real model on this computer: how many it works out, and how long it takes. */
    static void model() throws Exception {
        Models models = new Models(TestKit.tempDir("shape"));
        int read = 0;
        // TestKit keeps every test away from real models; this one is asked for by hand, and the cloud stays out of reach.
        Models.sendTo(Map.of(Models.Provider.LOCAL, java.net.URI.create("http://127.0.0.1:8000/v1/"), Models.Provider.ANTHROPIC, java.net.URI.create("http://127.0.0.1:9/v1/"),
                Models.Provider.OPENAI, java.net.URI.create("http://127.0.0.1:9/v1/"), Models.Provider.GEMINI, java.net.URI.create("http://127.0.0.1:9/v1/")));
        for (var e : FORMS.entrySet()) {
            long t0 = System.nanoTime();
            Object[] said = {null};
            String answer = why(e.getKey(), List.of(), (a, b, c) -> said[0] = models.layout(a, b, c));
            // Every date, name and amount must be right, not only the sums.
            boolean right = answer.equals(why(e.getKey(), List.of(), (a, b, c) -> e.getValue()));
            if (right) read++;
            System.out.println((right ? "ok     " : "FAILED ") + (System.nanoTime() - t0) / 1_000_000 + " ms  " + e.getKey().lines().findFirst().orElse("").split(" {2,}")[0]
                    + "\n       " + said[0] + (right ? "" : "\n       " + answer));
        }
        System.out.println(read + " of " + FORMS.size() + " kinds of statement worked out");
    }

    static AnyStatement.Found open(String text, List<String> kept, Shape.Helper helper) throws Exception {
        return Statements.open(LayoutTest.pdf(text, null), "", null, kept, helper).found();
    }

    static String why(String text, List<String> kept, Shape.Helper helper) throws Exception {
        try {
            var f = open(text, kept, helper);
            return "read " + f.rows();
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    static String rows(AnyStatement.Found f) {
        return String.join("; ", f.rows().stream().map(r -> r.date() + " " + r.description() + " " + r.pence()).toList()) + " | " + f.opening() + " to " + f.closing();
    }

    static void reading(TestKit t) throws Exception {
        Map<String, String> easy = Map.of(
                NUMBERED, "2026-11-03 SUPERMARKT HAUPTSTRASSE -4550; 2026-11-09 GEHALT MUSTER GMBH 200000; 2026-11-17 MIETE -80000 | 100000 to 215450",
                MONTH_FIRST, "2026-11-03 CORNER STORE -1875; 2026-11-16 BOOKS -7500; 2026-11-30 FROM A FRIEND 2500 | 50000 to 43125",
                WHOLE, "2026-11-03 GROCER 24 -150000; 2026-11-09 WAGES 3000000; 2026-11-20 SHOES -250000 | 5000000 to 7600000",
                SPACES, "2026-11-03 BOULANGERIE -1240; 2026-11-12 VIREMENT 150000; 2026-11-25 LOYER -95000 | 200000 to 253760");
        Map<String, String> expected = new HashMap<>();
        easy.forEach((text, rows) -> expected.put(hard(text), rows));
        List<String> kept = new ArrayList<>();
        StringBuilder fixture = new StringBuilder();
        // What the page itself gives away needs no model.
        for (String text : EASY) {
            long t0 = System.nanoTime();
            var f = open(text, List.of(), (a, b, c) -> { throw new AssertionError("asked about " + text); });
            t.eq(easy.get(text), rows(f), "read by the app alone");
            t.yes(f.known(), "and remembered for its bank");
            t.yes((System.nanoTime() - t0) / 1_000_000 < 3000, "in good time");
            fixture.append("== ").append(text.lines().findFirst().orElse("").split(" {2,}")[0]).append(" alone\nnull\n").append(f.key()).append(" | ").append(rows(f)).append("\n-\n").append(text);
        }
        for (var e : FORMS.entrySet()) {
            String name = e.getKey().lines().findFirst().orElse("").split(" {2,}")[0];
            t.yes(!why(e.getKey(), List.of(), null).startsWith("read"), name + ": not read by the app alone");
            List<String> shown = new ArrayList<>();
            var f = open(e.getKey(), List.of(), (system, page, form) -> { shown.add(page); return e.getValue(); });
            t.eq(expected.get(e.getKey()), rows(f), name + ": read with the model's help");
            t.yes(f.known() && f.key().contains("|shape|"), name + ": remembered for its bank " + f.key());
            String page = shown.getFirst().replaceAll("(?m)^\\d+: |^Hint: .*$", "");
            t.yes(!page.matches("(?s).*[0-8].*"), name + ": every digit the model sees is a 9\n" + page);
            for (String word : e.getKey().split("[^\\p{L}]+"))
                if (word.length() > 4 && !List.of("posted").contains(word.toLowerCase())) t.yes(!page.contains(word), name + ": the model never sees " + word);
            String digits = f.shape().replaceAll("\"dateWord\":\\d", "");
            t.yes(!digits.matches(".*\\d.*") && !f.shape().contains("erika"), name + ": nothing about the person or the money is kept " + f.shape());
            kept.add(f.shape());
            fixture.append("== ").append(name).append('\n').append(Json.write(e.getValue())).append('\n').append(f.key()).append(" | ").append(rows(f)).append('\n')
                    .append(Integer.toHexString(shown.getFirst().hashCode())).append('\n').append(e.getKey());
        }
        // The phone's ShapeTest reads the same samples, and must see, show and answer the same.
        Path shared = Path.of("test/fixtures/new-statements.txt");
        if (Boolean.getBoolean("write.fixture")) Files.writeString(shared, fixture);
        t.eq(fixture.toString(), Files.readString(shared).replace("\r\n", "\n"), "the samples the phone is tested with");
        // The next statement of each kind, with every shape known: the right one is found and no model is asked.
        for (String text : FORMS.keySet()) {
            var again = open(text, kept, (a, b, c) -> { throw new AssertionError("asked again"); });
            t.eq(expected.get(text), rows(again), "read again without a model");
            t.eq(open(text, List.of(), (a, b, c) -> FORMS.get(text)).key(), again.key(), "and known as the same kind");
        }
        // A model that has the order of day and month wrong is put right by the dates themselves.
        t.eq(easy.get(MONTH_FIRST), rows(open(MONTH_FIRST, List.of(), (a, b, c) -> form(0, "day_month_year", "plain", List.of(2L), List.of(3L)))), "month first after all");
        String early = MONTH_FIRST.replace("11/16", "11/08").replace("11/30", "11/12"); // every day could be a month
        t.eq(easy.get(MONTH_FIRST).replace("11-16", "11-08").replace("11-30", "11-12"),
                rows(open(early, List.of(), (a, b, c) -> form(0, "day_month_year", "plain", List.of(2L), List.of(3L)))), "even when no day gives it away");
    }

    static void refusing(TestKit t) throws Exception {
        List<String> asked = new ArrayList<>();
        Shape.Helper counting = (a, b, c) -> { asked.add(b); return form(0, "day_month_year", "plain", List.of(), List.of()); };
        t.yes(!why("Dear reader\nThis is a letter of 12.50 about nothing\nGoodbye", List.of(), counting).startsWith("read"), "a letter is refused");
        t.yes(!why(NUMBERED.replace("2.954,50", "2.954,51"), List.of(), null).startsWith("read"), "nor does the app alone take figures that do not follow on");
        t.yes(!why(MONTH_FIRST.replace("431.25", "431.26"), List.of(), null).startsWith("read"), "or a wrong closing balance");
        t.eq(0, asked.size(), "and no model is asked about it");
        t.yes(!why(hard(NUMBERED).replace("2.954,50", "2.954,51"), List.of(), (a, b, c) -> FORMS.get(hard(NUMBERED))).startsWith("read"), "figures that do not follow on import nothing");
        t.yes(!why(hard(MONTH_FIRST).replace("431.25", "431.26"), List.of(), (a, b, c) -> FORMS.get(hard(MONTH_FIRST))).startsWith("read"), "nor a wrong closing balance");
        for (Object bad : Arrays.asList(null, "text", Map.of(), List.of(), form(99, "day_month_year", "plain", List.of(), List.of()), form(0, "'; DROP TABLE", "plain", List.of(), List.of()),
                form(0, "day_month_year", "plain", List.of(-5L, 9999L), List.of(0L)), form(2, "year_month_day", "whole", List.of(1L, 2L), List.of(1L, 2L))))
            t.yes(!why(hard(NUMBERED), List.of(), (a, b, c) -> bad).startsWith("read"), "a useless answer imports nothing: " + bad);
        Shape.Helper off = (a, b, c) -> { throw new IllegalArgumentException("The local model did not answer. Check it is running."); };
        t.yes(why(hard(NUMBERED), List.of(), off).contains("Type them as printed"), "with the model off, the balances can be typed");
        try {
            Statements.open(LayoutTest.pdf(hard(NUMBERED), null), "", new long[] {100000, 215450}, List.of(), off);
            t.eq("refused", "read", "typed balances do not make a wrong line right");
        } catch (IllegalArgumentException e) {
            t.yes(e.getMessage().endsWith("Check it is running."), "and then says the model is off: " + e.getMessage());
        }
        for (String bad : List.of("{}", "nonsense", "{\"dateWord\":0,\"order\":\"day_month_year\",\"amounts\":\"plain\",\"opening\":[\"<b>1</b>\"],\"closing\":[],\"skip\":[]}"))
            t.yes(!why(hard(NUMBERED), List.of(bad), null).startsWith("read"), "a damaged kept shape is passed over: " + bad);
    }

    /** Through the app, with a pretend model on this computer and a cloud model, which must hear nothing until it is allowed, and then only the outline. */
    static void live(TestKit t) throws Exception {
        List<String> local = Collections.synchronizedList(new ArrayList<>()), cloud = Collections.synchronizedList(new ArrayList<>());
        HttpServer fake = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        fake.createContext("/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean here = x.getRequestURI().getPath().startsWith("/local");
            if (!body.isEmpty()) (here ? local : cloud).add(body);
            byte[] out = Json.write(body.isEmpty() ? Map.of("data", List.of(Map.of("id", "big-one")))
                    : Map.of("choices", List.of(Map.of("message", Map.of("content", Json.write(FORMS.get(hard(NUMBERED)))))), "content", List.of(Map.of("type", "text", "text", Json.write(FORMS.get(hard(NUMBERED))))))).getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        fake.start();
        String base = "http://127.0.0.1:" + fake.getAddress().getPort();
        Models old = App.models;
        Path dir = TestKit.tempDir("shape");
        Store store = new Store(dir.resolve("spend.db"));
        var server = App.start(store, 0);
        try {
            Models.sendTo(Map.of(Models.Provider.LOCAL, URI.create(base + "/local/v1/"), Models.Provider.OPENAI, URI.create(base + "/cloud/v1/"),
                    Models.Provider.ANTHROPIC, URI.create(base + "/cloud/v1/"), Models.Provider.GEMINI, URI.create(base + "/cloud/v1/")));
            App.models = new Models(dir);
            App.models.saveKey("openai", "made-up-key-0123456789");
            App.models.choose(Map.of("provider", "openai", "model", "big-one", "bills", true, "questions", true));
            cloud.clear();
            int port = server.getAddress().getPort();
            Map<String, Object> first = send(port, hard(NUMBERED), Map.of());
            t.eq(true, first.get("learn"), "shown before it is imported " + first);
            t.eq(3L, first.get("read"), "three payments found");
            t.eq(0, TestKit.list(store.payments().get("transactions")).size(), "nothing imported yet");
            Map<String, Object> done = send(port, hard(NUMBERED), Map.of("account", "Musterbank", "country", "uk", "auto", true, "shape", first.get("shape")));
            t.eq(3L, done.get("added"), "imported once agreed " + done);
            t.eq(1, local.size(), "the model was asked once");
            t.eq(1, store.shapes().size(), "and its answer kept");
            String next = """
                    Musterbank Beispielstadt                       www.musterbank.com
                    Anfangssaldo                                                2.154,50
                    Nr   Buchung      Text                         Betrag       Saldo
                    1    02.12.2026   APOTHEKE                     -4,50        2.150,00
                    2    05.12.2026   BUCHLADEN                    -50,00       2.100,00
                    3    09.12.2026   KINO                         -10,00       2.090,00
                    Endsaldo                                                    2.090,00
                    """;
            Map<String, Object> later = send(port, next, Map.of());
            t.eq(3L, later.get("added"), "next month's is imported without asking " + later);
            t.eq(1, local.size(), "and without the model");
            t.eq(0, cloud.size(), "a cloud model is sent none of it unless that is turned on");
            String all = String.join("", local);
            t.yes(!all.contains("ERIKA") && !all.contains("12345678") && !all.contains("954,50"), "nor does the model here see a name, a number or an amount");
            for (String provider : List.of("anthropic", "openai", "gemini")) {
                App.models.saveKey(provider, "made-up-key-0123456789");
                App.models.choose(Map.of("provider", provider, "model", "big-one", "bills", false, "questions", false, "layouts", true));
                cloud.clear();
                t.eq(3L, send(port, hard(NUMBERED).replace("www.musterbank.com", "www." + provider + "bank.com").replace("-800,00", "-800,01").replace("2.154,50", "2.154,49"), Map.of()).get("read"), provider + ": works it out when allowed");
                // An outline is the same whatever the figures were, so the first kind is known already and nobody is asked.
                t.eq(0, cloud.size(), provider + ": not asked about a kind already known");
                store.forgetLayout((String) store.layouts().getFirst().get("key"));
                t.eq(3L, send(port, hard(NUMBERED), Map.of()).get("read"), provider + ": asked about one that is not");
                t.eq(1, cloud.size(), provider + ": once");
                String sent = cloud.getFirst();
                t.yes(!sent.contains("ERIKA") && !sent.contains("12345678") && !sent.contains("954,50") && !sent.contains("SUPERMARKT") && !sent.contains("usterbank")
                        && sent.contains("XXXXXXXXXX") && sent.contains("999,99"), provider + ": sees the outline and nothing else");
                store.saveLayout("x|shape|1", "Musterbank", true);
                store.saveShape("x|shape|1", (String) first.get("shape"));
            }
            // A sync carries how to read a kind, and a damaged one is dropped.
            Store other = new Store(TestKit.tempDir("shape").resolve("spend.db"));
            other.mergeLayouts(store.layoutsForPhone());
            t.eq(store.shapes(), other.shapes(), "the phone and the laptop share what was learned");
            other.mergeLayouts(List.of(Store.map("key", "y|shape|2", "account", "Other", "auto", 1L, "changed", "2026-12-01T00:00:00.000Z", "shape", "{\"dateWord\":99}")));
            t.eq(store.shapes(), other.shapes(), "but not a damaged one");
            store.forgetLayout("x|shape|1");
            t.eq(List.of(), store.shapes(), "forgetting the kind forgets how to read it");
        } finally {
            App.models = old;
            server.stop(0);
            fake.stop(0);
        }
    }

    static Map<String, Object> send(int port, String text, Map<String, Object> answer) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/statement?file=made-up.pdf")).header("X-Spend", "1");
        if (!answer.isEmpty()) b.header("X-Layout", URLEncoder.encode(Json.write(answer), StandardCharsets.UTF_8));
        try (HttpClient c = HttpClient.newHttpClient()) {
            return TestKit.map(Json.parse(c.send(b.POST(HttpRequest.BodyPublishers.ofByteArray(LayoutTest.pdf(text, null))).build(), HttpResponse.BodyHandlers.ofString()).body()));
        }
    }
}
