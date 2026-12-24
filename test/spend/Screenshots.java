package spend;

import spend.money.*;
import spend.statements.*;
import spend.bills.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Takes the dashboard pictures in docs/images, from a throwaway database filled with invented data.
 * Every name, shop visit and amount here is made up. Run with scripts\screenshots.ps1.
 */
public class Screenshots {
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "docs/images");
        Files.createDirectories(out);
        Path edge = WebTest.findEdge();
        if (edge == null) throw new IllegalStateException("Microsoft Edge not found.");
        Path dir = TestKit.tempDir("shots");
        Store store = new Store(dir.resolve("demo.db"));
        fill(store);
        App.model = prompt -> "{\"categories\":[\"Groceries\"],\"from\":\"2026-06-01\",\"to\":\"2026-11-30\",\"groupBy\":\"month\"}";
        var server = App.start(store, 0);
        String base = "http://localhost:" + server.getAddress().getPort() + "/";
        Process browser = new ProcessBuilder(edge.toString(), "--headless=new", "--disable-gpu", "--no-first-run",
                "--no-default-browser-check", "--disable-extensions", "--disable-sync", "--window-size=1440,900",
                "--hide-scrollbars", "--user-data-dir=" + dir.resolve("profile"), "--remote-debugging-port=0", "about:blank")
                .redirectErrorStream(true).redirectOutput(dir.resolve("edge.log").toFile()).start();
        try (WebTest.Cdp page = WebTest.Cdp.open(dir.resolve("profile"))) {
            page.call("Emulation.setDeviceMetricsOverride", Map.of("width", 1440, "height", 900, "deviceScaleFactor", 1, "mobile", false));
            page.go(base);
            page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
            month(page, "2026-11");
            for (String tab : List.of("overview", "spending", "transactions", "groceries", "gifts", "trips", "goals", "import")) {
                show(page, tab);
                shot(page, out.resolve("laptop-" + tab + ".png"));
            }
            show(page, "insights");
            page.eval("$('question').value = 'Groceries by month since June'; $('ask').requestSubmit(); true");
            Thread.sleep(1500);
            shot(page, out.resolve("laptop-insights.png"));
            show(page, "overview");
            page.eval("$('theme').click(); true");
            Thread.sleep(600);
            shot(page, out.resolve("laptop-overview-light.png"));
            page.eval("$('theme').click(); $('bell').click(); true");
            Thread.sleep(600);
            shot(page, out.resolve("laptop-notifications.png"));
            page.eval("$('drawerClose').click(); $('findOpen').click(); $('findText').value = 'groceries'; $('findText').oninput(); true");
            Thread.sleep(400);
            shot(page, out.resolve("laptop-find.png"));
        } finally {
            browser.destroy();
            browser.waitFor(10, TimeUnit.SECONDS);
            server.stop(0);
        }
        System.out.println("Pictures written to " + out.toAbsolutePath());
        System.exit(0);
    }

    static void month(WebTest.Cdp page, String month) throws Exception {
        page.eval("$('month').value = '" + month + "'; $('month').dispatchEvent(new Event('change')); true");
        Thread.sleep(1200);
    }

    static void show(WebTest.Cdp page, String tab) throws Exception {
        page.eval("document.querySelector('[data-tab=" + tab + "]').click(); window.scrollTo(0, 0); true");
        Thread.sleep(900);
    }

    static void shot(WebTest.Cdp page, Path file) throws Exception {
        String png = (String) page.call("Page.captureScreenshot", Map.of("format", "png")).get("data");
        Files.write(file, Base64.getDecoder().decode(png));
        System.out.println("  " + file.getFileName());
    }

    /** Six months of an invented household's spending. */
    static void fill(Store store) throws Exception {
        Random r = new Random(7);
        StringBuilder current = new StringBuilder("Date,Description,Amount\n");
        StringBuilder card = new StringBuilder("Date,Description,Amount\n");
        List<Object[]> bills = new ArrayList<>(); // date, total, items of each grocery shop
        String[][] groceries = {{"TESCO STORES", "Tesco"}, {"SAINSBURYS S/MKTS", "Sainsbury's"}, {"LIDL GB", "Lidl"}, {"ALDI STORES", "Aldi"}};
        String[] products = {"Semi skimmed milk 2L", "Free range eggs 12", "Wholemeal bread", "Bananas", "Chicken breast 600g",
                "Basmati rice 1kg", "Cheddar 400g", "Greek yoghurt", "Tomatoes", "Pasta 500g", "Orange juice 1L", "Coffee beans"};
        String[] eating = {"DELIVEROO", "PRET A MANGER", "NANDOS", "COSTA COFFEE", "GREGGS"};
        String[] shopping = {"AMAZON.CO.UK MARKETPLACE", "PRIMARK", "ARGOS", "IKEA", "JOHN LEWIS"};
        for (YearMonth m = YearMonth.of(2026, 6); !m.isAfter(YearMonth.of(2026, 11)); m = m.plusMonths(1)) {
            line(current, m.atDay(25), "ACME LTD SALARY", 285000);
            line(current, m.atDay(1), "RENT LANDLORD SO", -95000);
            line(current, m.atDay(2), "COUNCIL TAX", -15400);
            line(current, m.atDay(3), "OCTOPUS ENERGY", -(7800 + r.nextInt(2500)));
            line(current, m.atDay(5), "EE LIMITED", -2000);
            line(current, m.atDay(6), "VIRGIN MEDIA", -3500);
            line(current, m.atDay(8), "NETFLIX.COM", -1099);
            line(current, m.atDay(9), "SPOTIFY", -1199);
            line(current, m.atDay(12), "PUREGYM", -2499);
            line(current, m.atDay(13), "TO SAVINGS ACCOUNT", m.getMonthValue() == 9 ? 15000 : -(20000 + 2500 * m.getMonthValue() % 10000));
            line(current, m.atDay(14), "HSBC CARD PYMT", -60000);
            line(card, m.atDay(15), "PAYMENT RECEIVED THANK YOU", 60000);
            for (int week = 0; week < 4; week++) {
                LocalDate d = m.atDay(3 + week * 7);
                String[] g = groceries[r.nextInt(groceries.length)];
                int n = 7 + r.nextInt(6);
                long total = 0;
                List<Receipts.Line> lines = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    long price = 120 + r.nextInt(520);
                    total += price;
                    lines.add(new Receipts.Line(d, g[1], products[r.nextInt(products.length)], 1, price, "", 0));
                }
                line(card, d, g[0], -total);
                bills.add(new Object[] {d, total, lines});
                line(card, d.plusDays(2), eating[r.nextInt(eating.length)], -(1900 + r.nextInt(3200)));
                line(card, d.plusDays(4), "TFL TRAVEL CH", -(280 + r.nextInt(900)));
            }
            line(card, m.atDay(18), shopping[r.nextInt(shopping.length)], -(1500 + r.nextInt(6000)));
            line(card, m.atDay(20), "BOOTS", -(400 + r.nextInt(1500)));
            if (m.getMonthValue() % 2 == 0) line(card, m.atDay(22), "ODEON CINEMAS", -2400);
            if (m.getMonthValue() == 9) line(card, m.atDay(10), "TRAINLINE", -8650);
        }
        line(card, LocalDate.of(2026, 11, 26), "VOUCHERSTORE UK", -4000);
        LocalDate away = LocalDate.of(2026, 10, 19);
        line(current, LocalDate.of(2026, 7, 8), "MADEUP AIRWAYS", -21840);
        line(current, away, "ALPENBLICK HOTEL INNSBRUCK AUT", -38600);
        line(current, away, "CAFE EDELWEISS INNSBRUCK AUT", -2415);
        line(current, away.plusDays(1), "NORDKETTE CABLE CAR INNSBRUCK AUT", -4480);
        line(current, away.plusDays(2), "GASTHAUS ADLER INNSBRUCK AUT", -5260);
        line(current, away.plusDays(2), "SOUVENIR SHOP INNSBRUCK AUT", -1890);
        line(current, away.plusDays(3), "TAXI TIROL INNSBRUCK AUT", -1650);
        store.add("Monzo", Csv.parse(current.toString(), false), "csv", "demo-current.csv");
        store.saveTrip("", "Tyrol 2026", away.toString(), away.plusDays(4).toString(), 100000, "hotel:45000,food:15000");
        String tyrol = (String) ((Map<?, ?>) ((List<?>) store.trips().get("trips")).getFirst()).get("id");
        store.setTripPayments(store.linesForPhone().stream().filter(l -> "MADEUP AIRWAYS".equals(l.get("description"))).map(l -> l.get("id")).toList(), tyrol, "");
        store.add("HSBC Rewards credit card", Csv.parse(card.toString(), false), "csv", "demo-card.csv");
        for (int i = 0; i < bills.size() - 1; i++) { // the latest shop is left without items, as a reminder shows
            Object[] b = bills.get(i);
            var match = store.paymentsFor(b[0].toString(), (Long) b[1]);
            @SuppressWarnings("unchecked") List<Receipts.Line> lines = (List<Receipts.Line>) b[2];
            if (!match.isEmpty()) store.setItems((String) match.get(0).get("id"), lines, false);
        }
        store.weeklyDone();
        for (Map<String, Object> l : store.allLines()) // money put aside, and taken out once
            if ("TO SAVINGS ACCOUNT".equals(l.get("description"))) {
                @SuppressWarnings("unchecked") var month = (List<Map<String, Object>>) store.summary((String) l.get("month")).get("transactions");
                for (var t : month) if ("TO SAVINGS ACCOUNT".equals(t.get("description"))) store.setCategory((String) t.get("id"), "Savings", null);
            }
        // A bill from after the latest statement, waiting for its payment.
        store.addAwaiting("2026-12-02", "Tesco", 2385, List.of(
                new Receipts.Line(LocalDate.of(2026, 12, 2), "Tesco", "Bananas", 1, 115, null, 0),
                new Receipts.Line(LocalDate.of(2026, 12, 2), "Tesco", "Chicken breast 600g", 1, 520, null, 0),
                new Receipts.Line(LocalDate.of(2026, 12, 2), "Tesco", "Coffee beans", 1, 650, null, 0),
                new Receipts.Line(LocalDate.of(2026, 12, 2), "Tesco", "Cheddar 400g", 2, 1100, null, 0)), false);
        store.setBudget("Groceries", 30000);
        store.setBudget("Eating out", 12000);
        store.setBudget("Shopping", 10000);
        store.setBudget("Transport", 8000);
        store.setBalance("Savings account", "asset", 640000);
        store.setBalance("Current account", "asset", 182000);
        store.setBalance("Credit card", "liability", 41000);
        store.setGoal("Emergency fund", 600000, 420000, "2027-06-30");
        store.setGoal("Summer holiday", 180000, 65000, "2027-07-31");
    }

    static void line(StringBuilder b, LocalDate d, String description, long pence) {
        b.append(d.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))).append(',').append(description).append(',')
                .append(pence < 0 ? "-" : "").append(Math.abs(pence) / 100).append('.').append(String.format("%02d", Math.abs(pence) % 100)).append('\n');
    }
}
