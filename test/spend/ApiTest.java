package spend;

import spend.money.*;
import spend.statements.*;

import static spend.TestKit.find;
import static spend.TestKit.list;
import static spend.TestKit.map;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Walks every part of the laptop dashboard's web interface, as its page uses it, against a fresh
 * database of made-up payments: each change is made through the API and then looked for in the summary.
 */
public class ApiTest {
    static final String MONTH = "2026-11";

    public static void main(String[] args) throws Exception {
        System.setProperty("jdk.httpclient.allowRestrictedHeaders", "host"); // to try a foreign Host name
        TestKit t = new TestKit("ApiTest");
        Store store = new Store(TestKit.tempDir("api").resolve("api.db"));
        App.model = prompt -> prompt.contains("Return JSON") || prompt.contains("categories")
                ? "{\"categories\":[\"Groceries\"],\"from\":\"2026-11-01\",\"to\":\"2026-11-30\",\"groupBy\":\"none\"}"
                : "{}";
        var server = App.start(store, 0);
        try {
            run(t, new TestKit.Web(server.getAddress().getPort()));
        } catch (Exception e) {
            e.printStackTrace();
            t.eq("no exception", e.toString(), "suite ran to the end");
        } finally {
            server.stop(0);
        }
        System.exit(t.finish());
    }

    static void run(TestKit t, TestKit.Web web) throws Exception {
        // ---- the page itself, and the guards around it
        Object page = web.get("/");
        t.eq(200, web.status, "page served");
        // The page loads its script from the app, and the policy forbids any inline or outside script.
        String csp = web.header("Content-Security-Policy");
        t.yes(csp.contains("script-src 'self'") && !csp.contains("script-src 'unsafe-inline'"), "no inline scripts allowed: " + csp);
        t.yes(page instanceof String html0 && html0.contains("src=\"/app.js\""), "page loads its script from /app.js");
        web.get("/app.js");
        t.eq(200, web.status, "the script is served");
        t.yes(web.header("Content-Type").startsWith("text/javascript"), "the script is javascript");
        t.yes(page.toString().contains("<title>"), "page is the dashboard");
        web.get("/nope");
        t.eq(404, web.status, "unknown page");
        web.post("/api/nope", "{}");
        t.eq(404, web.status, "unknown action");
        web.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(web.base + "/api/summary"))
                .header("Host", "evil.example"));
        t.eq(403, web.status, "other host names refused"); // stops DNS-rebinding pages
        web.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(web.base + "/api/budget"))
                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString("{}")).header("X-Spend", "1"));
        t.eq(403, web.status, "only GET and POST");
        web.post("/api/budget", "not json");
        t.eq(400, web.status, "bad JSON is a plain 400");
        learnedStatements(t, web);
        web.post("/api/budget", "[1]");
        t.eq("Expected a JSON object.", web.error(), "array instead of object");
        web.postBytes("/api/import?account=Monzo", new byte[App.MAX_BODY + 10]);
        t.eq("File is too large. The most is 5 MB.", web.error(), "oversized upload refused");
        web.postBytes("/api/import?account=Monzo", new byte[40 * 1024 * 1024]);
        t.eq("File is too large. The most is 5 MB.", web.error(), "and told so however large, not cut off");

        // ---- an empty database still gives a full summary
        Map<String, Object> empty = map(web.get("/api/summary"));
        t.eq(200, web.status, "empty summary");
        t.eq(List.of(), empty.get("transactions"), "no transactions yet");
        t.yes(empty.containsKey("savings") && empty.containsKey("overview"), "empty summary has every part");

        // ---- every API path the page calls exists on the server (the page's script lives in app.js)
        String html = Files.readString(java.nio.file.Path.of("web/app.js"), StandardCharsets.UTF_8);
        Matcher paths = Pattern.compile("'(/api/[a-z/]+)[?']").matcher(html);
        int checked = 0;
        while (paths.find()) {
            String path = paths.group(1);
            boolean get = List.of("/api/summary", "/api/payments", "/api/purchases", "/api/product", "/api/bill/payments", "/api/layouts", "/api/trips", "/api/refund/options").contains(path);
            if (get) web.get(path);
            else web.post(path, "{}");
            t.yes(web.status != 404, "page calls a path the server has: " + path);
            t.yes(web.status != 500, "path fails politely with an empty request: " + path + " " + web.text);
            checked++;
        }
        t.yes(checked >= 25, "found the page's API paths (" + checked + ")");

        // ---- import a made-up CSV
        String csv = """
                Date,Description,Amount
                01/11/2026,TESCO STORES 1234,-45.20
                02/11/2026,PERKSATWORK GIFTCARD,-47.50
                05/11/2026,ACME LTD SALARY,2500.00
                08/11/2026,EE MOBILE,-20.00
                10/11/2026,COFFEE HOUSE LONDON,-3.50
                12/10/2026,TESCO STORES 1234,-30.00
                """;
        Map<String, Object> added = map(web.post("/api/import?account=Monzo&file=made-up.csv", csv));
        t.eq(200, web.status, "CSV imported " + web.text);
        t.eq(6L, added.get("added"), "six rows added");
        added = map(web.post("/api/import?account=Monzo&file=made-up.csv", csv));
        t.eq(0L, added.get("added"), "the same file again adds nothing");
        web.post("/api/import?account=", csv);
        t.eq("Choose an account.", web.error(), "account needed");
        web.post("/api/import?account=Monzo", "a,b\n");
        t.eq(400, web.status, "unreadable CSV refused");

        Map<String, Object> s = summary(web);
        t.eq(MONTH, s.get("month"), "latest month chosen by default");
        t.eq(List.of("2026-11", "2026-10"), s.get("months"), "months listed newest first");
        t.eq(5, list(s.get("transactions")).size(), "five November payments");
        t.eq(250000L, s.get("income"), "salary counted as income");
        t.yes(((Long) s.get("total")) > 0, "November spending counted");
        t.eq(1, list(s.get("imports")).size(), "one import listed");
        t.eq("made-up.csv", list(s.get("imports")).get(0).get("file"), "file name kept");

        // ---- categories, rules, subcategories
        String coffee = idOf(s, "COFFEE HOUSE LONDON");
        Map<String, Object> set = map(web.post("/api/category",
                "{\"id\":\"" + coffee + "\",\"category\":\"Eating out\",\"keyword\":\"coffee house\"}"));
        t.eq(200, web.status, "category set " + web.text);
        t.eq("Eating out", set.get("category"), "category returned");
        s = summary(web);
        t.eq("Eating out", txn(s, coffee).get("category"), "category shown");
        t.yes(find(s.get("rules"), "keyword", "coffee house") != null, "rule saved");
        web.post("/api/rule", "{\"old\":\"coffee house\",\"keyword\":\"coffee\",\"category\":\"Eating out\"}");
        t.eq(200, web.status, "rule changed");
        t.yes(find(summary(web).get("rules"), "keyword", "coffee") != null, "changed rule shown");
        web.post("/api/rule", "{\"old\":\"coffee\",\"keyword\":\"ab\",\"category\":\"Eating out\"}");
        t.eq("A rule needs at least 3 characters.", web.error(), "short rule refused");
        web.post("/api/rule/delete", "{\"keyword\":\"coffee\"}");
        t.eq(null, find(summary(web).get("rules"), "keyword", "coffee"), "rule removed");
        web.post("/api/rule/delete", "{\"keyword\":\"coffee\"}");
        t.eq("Unknown rule.", web.error(), "removing twice explained");
        web.post("/api/category", "{\"id\":\"nope\",\"category\":\"Eating out\"}");
        t.eq("Unknown transaction.", web.error(), "unknown transaction");
        web.post("/api/category/parent", "{\"category\":\"Eating out\",\"parent\":\"Treats\"}");
        t.eq(200, web.status, "subcategory set " + web.text);
        t.eq("Treats", find(summary(web).get("spendCategories"), "name", "Eating out").get("parent"), "parent shown");
        web.post("/api/category/parent", "{\"category\":\"Treats\",\"parent\":\"Treats\"}");
        t.eq(400, web.status, "category under itself refused");
        web.post("/api/category/parent", "{\"category\":\"Eating out\",\"parent\":\"\"}");
        t.eq(null, find(summary(web).get("spendCategories"), "name", "Eating out").get("parent"), "parent cleared");

        // ---- budgets
        web.post("/api/budget", "{\"category\":\"Groceries\",\"pence\":20000}");
        t.eq(200, web.status, "budget set " + web.text);
        Map<String, Object> groceries = find(summary(web).get("categories"), "name", "Groceries");
        t.eq(20000L, groceries == null ? null : groceries.get("budget"), "budget shown");
        web.post("/api/budget", "{\"category\":\"Groceries\",\"pence\":-1}");
        t.eq("A budget cannot be negative.", web.error(), "negative budget");
        web.post("/api/budget", "{\"category\":\"Groceries\",\"pence\":\"10\"}");
        t.eq("Budget must be a number.", web.error(), "budget as text");
        web.post("/api/budget", "{\"category\":\"Groceries\",\"pence\":0}");
        groceries = find(summary(web).get("categories"), "name", "Groceries");
        t.yes(groceries == null || groceries.get("budget") == null || Long.valueOf(0).equals(groceries.get("budget")),
                "zero removes the budget");

        // ---- net worth and goals
        web.post("/api/balance", "{\"name\":\"Savings pot\",\"kind\":\"asset\",\"pence\":500000}");
        web.post("/api/balance", "{\"name\":\"Car loan\",\"kind\":\"liability\",\"pence\":200000}");
        t.eq(2, list(summary(web).get("balances")).size(), "two balances");
        web.post("/api/balance", "{\"name\":\"X\",\"kind\":\"cash\",\"pence\":1}");
        t.eq("Choose asset or debt.", web.error(), "unknown balance kind");
        web.post("/api/balance", "{\"name\":\"X\",\"kind\":\"asset\",\"pence\":\"lots\"}");
        t.eq("Enter an amount.", web.error(), "amount as text");
        web.post("/api/balance/delete", "{\"name\":\"Car loan\"}");
        t.eq(1, list(summary(web).get("balances")).size(), "balance removed");
        web.post("/api/savings/start", "{\"pence\":25000}");
        t.eq(25000L, map(summary(web).get("savingsPot")).get("start"), "savings from before the first statement");
        web.post("/api/savings/start", "{\"pence\":-1}");
        t.eq(400, web.status, "never below zero");
        web.post("/api/savings/start", "{}");
        t.eq(400, web.status, "or missing");
        web.post("/api/savings/start", "{\"pence\":0}");
        t.eq(0L, map(summary(web).get("savingsPot")).get("start"), "and removed again");
        web.post("/api/goal", "{\"name\":\"Holiday\",\"target\":150000,\"saved\":20000,\"due\":\"2027-06-01\"}");
        t.eq(200, web.status, "goal set " + web.text);
        t.eq("2027-06-01", find(summary(web).get("goals"), "name", "Holiday").get("due"), "goal shown");
        web.post("/api/goal", "{\"name\":\"Holiday\",\"target\":150000,\"saved\":0,\"due\":\"June\"}");
        t.eq("Enter a valid date, such as 2026-11-30.", web.error(), "bad goal date explained");
        web.post("/api/goal", "{\"name\":\"Bike\",\"target\":0,\"saved\":0,\"due\":\"\"}");
        t.eq(400, web.status, "goal of nothing refused");
        web.post("/api/goal/delete", "{\"name\":\"Holiday\"}");
        t.eq(0, list(summary(web).get("goals")).size(), "goal removed");

        // ---- gift cards
        String perks = idOf(s, "PERKSATWORK GIFTCARD");
        web.post("/api/category", "{\"id\":\"" + perks + "\",\"category\":\"" + Store.GIFT_CARDS + "\"}");
        s = summary(web);
        Map<String, Object> card = find(s.get("giftCards"), "id", perks);
        t.yes(card != null, "payment became a gift card " + s.get("giftCards"));
        web.post("/api/giftcard", "{\"id\":\"" + perks + "\",\"face\":5000,\"label\":\"Shop card\",\"ref\":\"\"}");
        t.eq(200, web.status, "gift card value set " + web.text);
        web.post("/api/giftcard", "{\"id\":\"" + perks + "\",\"face\":5000,\"label\":\"Shop card\",\"ref\":\"ABC\"}");
        t.eq("Unrecognised order number.", web.error(), "bad order number");
        web.post("/api/giftcard/use", "{\"id\":\"" + perks + "\",\"date\":\"2026-11-15\",\"shop\":\"Shop\","
                + "\"value\":2000,\"category\":\"Clothes\"}");
        t.eq(200, web.status, "gift card used " + web.text);
        card = find(summary(web).get("giftCards"), "id", perks);
        t.eq(3000L, card.get("left"), "value left on the card");
        web.post("/api/giftcard/use", "{\"id\":\"" + perks + "\",\"date\":\"2026-11-15\",\"shop\":\"Shop\","
                + "\"value\":9000,\"category\":\"Clothes\"}");
        t.eq("Only £30.00 is left on this card.", web.error(), "can't spend more than is left");
        web.post("/api/giftcard/use", "{\"id\":\"" + perks + "\",\"date\":\"2026-10-01\",\"shop\":\"Shop\","
                + "\"value\":100,\"category\":\"Clothes\"}");
        t.eq("That is before the card was bought.", web.error(), "use before purchase refused");
        web.post("/api/giftcard/use", "{\"id\":\"" + perks + "\",\"date\":\"\",\"shop\":\"Shop\",\"value\":1,\"category\":\"Clothes\"}");
        t.eq("Choose the date of the purchase.", web.error(), "use needs a date");
        String use = (String) list(card.get("uses")).get(0).get("id");
        web.post("/api/giftcard/undo", "{\"id\":\"" + use + "\"}");
        t.eq(5000L, find(summary(web).get("giftCards"), "id", perks).get("left"), "use undone");
        web.post("/api/giftcard/used", "{\"ids\":[\"" + perks + "\"],\"until\":\"2026-11-30\"}");
        t.eq(0L, find(summary(web).get("giftCards"), "id", perks).get("left"), "used up " + web.text);
        web.post("/api/giftcard/used", "{\"ids\":[],\"until\":\"\"}");
        t.eq("Choose some cards.", web.error(), "which cards is needed");
        web.post("/api/giftcard/used", "{\"ids\":[\"" + perks + "\"],\"until\":\"\"}");
        t.eq(5000L, find(summary(web).get("giftCards"), "id", perks).get("left"), "put back");
        web.post("/api/giftcard/back", "{\"cards\":[\"" + perks + "\"],\"payment\":\"nope\"}");
        t.eq("Choose money you received.", web.error(), "paid back with what");
        web.post("/api/giftcard/back", "{\"cards\":[\"" + perks + "\"],\"payment\":\"\"}");
        t.eq(200, web.status, "nobody paid it back " + web.text);
        web.post("/api/giftcard/notback", "{\"payment\":\"nope\"}");
        t.eq("Unknown payment.", web.error(), "which payment is needed");
        web.post("/api/refund", "{\"refund\":\"nope\",\"payment\":\"\"}");
        t.eq("Choose money you received.", web.error(), "a refund is money received");
        web.get("/api/refund/options?id=nope");
        t.eq("Only spending and income can be a refund.", web.error(), "nothing to choose for an unknown payment");
        web.post("/api/giftcard/mark", "{\"id\":\"" + perks + "\",\"gift\":false}");
        t.eq(200, web.status, "not a gift card " + web.text);
        t.eq(null, find(summary(web).get("giftCards"), "id", perks), "off the gift card list");
        web.post("/api/giftcard/mark", "{\"id\":\"" + perks + "\",\"gift\":true}");
        t.yes(find(summary(web).get("giftCards"), "id", perks) != null, "and back on");
        web.post("/api/giftcard/mark", "{\"id\":\"" + perks + "\"}");
        t.eq("Say whether it is a gift card.", web.error(), "yes or no is needed");
        web.post("/api/giftcard/paid", "{\"id\":\"" + perks + "\",\"how\":\"card\"}");
        t.eq("Unknown gift card payment.", web.error(), "only a gift card payment can be paid another way");
        web.post("/api/giftcard/paid", "{\"id\":\"" + perks + "\",\"how\":\"magic\"}");
        t.eq("Choose bank card, cash or gift card.", web.error(), "how it was paid is checked");
        web.post("/api/giftcard/paid", "{\"id\":\"" + perks + "\",\"how\":\"gift\"}");
        t.eq("This payment is on a bank statement, so your bank paid it, not a gift card.", web.error(), "the bank's own payment is not a gift card's");
        web.post("/api/date", "{\"id\":\"" + perks + "\",\"date\":\"2026-11-01\"}");
        t.eq("This date is from your bank's statement.", web.error(), "nor is its date changed");
        web.post("/api/date", "{\"id\":\"" + perks + "\",\"date\":\"soon\"}");
        t.eq(400, web.status, "a date is needed");
        web.post("/api/shop", "{\"id\":\"" + perks + "\",\"shop\":\"Lidl\"}");
        t.eq("This name is from your bank's statement.", web.error(), "nor is its name");
        web.post("/api/bill/add", "{\"shop\":\"\",\"date\":\"2026-11-01\",\"total\":300,\"items\":[]}");
        t.eq(400, web.status, "a checked bill needs its shop");
        web.post("/api/bill/add", "{\"shop\":\"Corner Shop\",\"date\":\"\",\"total\":300,\"items\":[]}");
        t.eq(400, web.status, "and its date");
        web.post("/api/bill/add", "{\"shop\":\"Corner Shop\",\"date\":\"2026-11-01\",\"total\":0,\"items\":[]}");
        t.eq("Enter the total that was paid.", web.error(), "and its total");
        web.post("/api/giftcard/points", "{\"date\":\"2026-11-20\",\"face\":1000,\"label\":\"Points card\",\"ref\":\"IOC-1234-123456\"}");
        t.eq(200, web.status, "points card added " + web.text);
        web.post("/api/giftcard/points", "{\"date\":\"2026-11-20\",\"face\":1000,\"label\":\"Points card\",\"ref\":\"IOC-1234-123456\"}");
        t.eq("That card is already saved.", web.error(), "points card not added twice");
        Map<String, Object> points = find(summary(web).get("giftCards"), "label", "Points card");
        t.eq(true, points.get("points"), "points card marked");
        web.post("/api/giftcard/points/delete", "{\"id\":\"" + points.get("id") + "\"}");
        t.eq(null, find(summary(web).get("giftCards"), "label", "Points card"), "points card removed");
        web.post("/api/giftcard/points/delete", "{\"id\":\"" + perks + "\"}");
        t.eq("Unknown points card.", web.error(), "a statement card can't be removed");
        web.post("/api/giftcard/match", "{\"entries\":[]}");
        t.eq(200, web.status, "matching no cards is fine");
        web.post("/api/giftcard/match", "{\"entries\":[{\"date\":1}]}");
        t.eq("A card could not be read.", web.error(), "bad card entry");
        web.post("/api/giftcard/pending/delete", "{\"key\":\"nothing\"}");
        t.yes(web.status == 200 || web.status == 400, "dropping an unknown waiting card is handled");

        // ---- bills: pasted text, matched to a payment
        String tesco = idOf(s, "TESCO STORES 1234");
        Map<String, Object> payments = map(web.get("/api/bill/payments?date=2026-11-01&total=4520"));
        t.yes(list(payments.get("payments")).stream().anyMatch(p -> tesco.equals(p.get("id"))),
                "payment offered for a bill total " + payments);
        web.post("/api/items", "{\"id\":\"" + tesco + "\",\"items\":[{\"name\":\"Milk\",\"quantity\":2,\"pence\":250},"
                + "{\"name\":\"Bread\",\"quantity\":1,\"pence\":4020}]}");
        t.eq(200, web.status, "items added by hand " + web.text);
        Map<String, Object> grocery = find(summary(web).get("groceries"), "id", tesco);
        t.yes(grocery != null && grocery.toString().contains("Milk"), "items shown with the payment " + grocery);
        web.post("/api/items", "{\"id\":\"" + tesco + "\",\"items\":[{\"quantity\":1}]}");
        t.eq("Each item needs a name.", web.error(), "item needs a name");
        StringBuilder many = new StringBuilder("{\"id\":\"" + tesco + "\",\"items\":[");
        for (int i = 0; i < 101; i++) many.append(i == 0 ? "" : ",").append("{\"name\":\"x\",\"quantity\":1,\"pence\":1}");
        web.post("/api/items", many + "]}");
        t.eq("Up to 100 items.", web.error(), "too many items");

        Map<String, Object> bill = map(web.post("/api/bill/text", """
                LIDL
                Bananas        1.20
                Cheese         2.30
                TOTAL          3.50
                Date: 10/11/26
                """));
        t.eq(200, web.status, "pasted bill read " + web.text);
        t.yes(bill.containsKey("payments"), "bill offered matching payments");
        web.post("/api/bill/text", "hello");
        t.yes(web.status == 400, "unreadable bill text explained, not a crash: " + web.text);
        String two = java.nio.file.Files.readString(java.nio.file.Path.of("test/fixtures/pdf-bills.txt")).split("(?m)^== Two invoices of one order paid separately[^\\n]*\\n[^\\n]*\\n")[1].split("(?m)^== ")[0];
        Map<String, Object> several = map(web.postBytes("/api/bill/text", LayoutTest.pdf(two, null)));
        t.eq(200, web.status, "a PDF of several bills read " + web.text);
        t.eq("2400 [1200]", several.get("total") + " " + ((List<?>) several.get("more")).stream().map(m -> ((Map<?, ?>) m).get("total")).toList(), "each bill in it, without the copy");
        web.post("/api/bill/delete", "{\"id\":\"nope\"}");
        t.yes(web.status != 500, "deleting an unknown bill is handled");

        // ---- products and purchases
        Map<String, Object> bought = map(web.get("/api/purchases?from=2026-11-01&to=2026-11-30&shops=&q="));
        t.eq(200, web.status, "purchases " + web.text);
        t.yes(bought.toString().contains("Milk"), "bought items listed");
        web.get("/api/purchases?from=x&to=2026-11-30");
        t.eq("Enter a valid date, such as 2026-11-30.", web.error(), "bad purchases date");
        web.get("/api/product?name=Milk&year=2026");
        t.eq(200, web.status, "product history " + web.text);
        web.post("/api/product/rename", "{\"from\":\"Milk\",\"to\":\"Whole milk\"}");
        t.eq(200, web.status, "product renamed " + web.text);
        t.yes(web.get("/api/purchases?from=2026-11-01&to=2026-11-30&shops=&q=whole").toString().contains("Whole milk"),
                "renamed product found");
        // ---- food types
        Map<String, Object> drinks = map(web.get("/api/purchases?from=2026-11-01&to=2026-11-30&shops=&q=&type=drinks"));
        t.eq(200, web.status, "purchases of one food type " + web.text);
        t.yes(drinks.toString().contains("Whole milk") && drinks.toString().contains("types="), "milk listed with its types");
        web.get("/api/purchases?from=2026-11-01&to=2026-11-30&type=steak");
        t.yes(web.status == 400 && web.error().startsWith("Unknown food type"), "unknown food type explained: " + web.text);
        web.post("/api/product/types", "{\"name\":\"Whole milk\",\"types\":[\"dairy\"]}");
        t.eq(200, web.status, "food type set " + web.text);
        t.yes(!web.get("/api/purchases?from=2026-11-01&to=2026-11-30&type=drinks").toString().contains("Whole milk"),
                "your type wins over the suggested one");
        web.post("/api/product/types", "{\"name\":\"Whole milk\",\"types\":\"dairy\"}");
        t.eq("Food types must be a list of names.", web.error(), "types must be a list");
        web.post("/api/product/types", "{\"name\":\"Whole milk\",\"types\":null}");
        t.yes(web.get("/api/purchases?from=2026-11-01&to=2026-11-30&type=drinks").toString().contains("Whole milk"),
                "back to the suggested type");
        web.post("/api/product/undo", "{\"name\":\"nothing\"}");
        t.yes(web.status != 500, "undo on an unknown name handled");

        // ---- receipt files
        Map<String, Object> receipts = map(web.post("/api/receipts?type=simple&file=r.csv",
                "date,store,item,quantity,total\n2026-11-03,Corner shop,Apples,3,1.50\n"));
        t.eq(200, web.status, "receipt file imported " + web.text);
        t.eq(1L, receipts.get("added"), "receipt line added");
        web.post("/api/receipts?type=other", "x");
        t.eq("Choose a receipt type.", web.error(), "receipt type needed");

        // ---- questions and advice, answered by the stand-in model
        Map<String, Object> answer = map(web.post("/api/ask", "{\"question\":\"Groceries in November?\"}"));
        t.eq(200, web.status, "question answered " + web.text);
        t.yes(answer.containsKey("query"), "answer shows what was looked up");
        web.post("/api/ask", "{\"question\":\"" + "x".repeat(301) + "\"}");
        t.eq("Ask a question of up to 300 characters.", web.error(), "long question refused");
        web.post("/api/ask", "{\"question\":\"   \"}");
        t.eq(400, web.status, "blank question refused");
        web.post("/api/advice", "{\"month\":\"" + MONTH + "\"}");
        t.eq(200, web.status, "review works even when the model says nothing useful " + web.text);
        web.post("/api/advice", "{}");
        t.eq("Choose a month.", web.error(), "review needs a month");

        // ---- reminders
        web.post("/api/reminder/weekly", "{}");
        t.eq(200, web.status, "weekly reminder done");

        // ---- money is shown in pence everywhere, with no gaps
        s = summary(web);
        for (Map<String, Object> row : list(s.get("transactions")))
            t.yes(row.get("pence") instanceof Long && row.get("date") instanceof String && row.get("id") instanceof String,
                    "transaction has id, date and pence: " + row);
        web.get("/api/summary?month=2026-13");
        t.eq(400, web.status, "impossible month refused");
        Map<String, Object> october = map(web.get("/api/summary?month=2026-10"));
        t.eq(1, list(october.get("transactions")).size(), "other month shown on request");
        t.eq(3000L, october.get("total"), "October total");
    }

    static Map<String, Object> summary(TestKit.Web web) throws Exception {
        return map(web.get("/api/summary?month=" + MONTH));
    }

    static Map<String, Object> txn(Map<String, Object> summary, String id) {
        return find(summary.get("transactions"), "id", id);
    }

    static String idOf(Map<String, Object> summary, String description) {
        for (Map<String, Object> r : list(summary.get("transactions")))
            if (String.valueOf(r.get("description")).contains(description)) return (String) r.get("id");
        throw new AssertionError("no payment " + description + " in " + summary.get("transactions"));
    }

    static Object statement(TestKit.Web web, byte[] pdf, String layout) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(web.base + "/api/statement?file=example.pdf&country=uk"))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(pdf)).header("X-Spend", "1");
        if (layout != null) request.header("X-Layout", java.net.URLEncoder.encode(layout, java.nio.charset.StandardCharsets.UTF_8));
        return web.send(request);
    }

    /** A bank the app has never seen: shown first, imported when confirmed, then recognised. */
    static void learnedStatements(TestKit t, TestKit.Web web) throws Exception {
        byte[] first = LayoutTest.pdf(LayoutTest.COLUMNS, null);
        Map<String, Object> shown = map(statement(web, first, null));
        t.eq("true Madeupsociety 4 uk", shown.get("learn") + " " + shown.get("account") + " " + shown.get("read") + " " + shown.get("country"), "a new kind is shown first");
        t.eq(0, ((List<?>) map(web.get("/api/layouts")).get("layouts")).size(), "and nothing is kept until confirmed");
        Map<String, Object> done = map(statement(web, first, "{\"account\":\"Example savings\",\"country\":\"uk\",\"auto\":true}"));
        t.eq("4 Example savings", done.get("added") + " " + done.get("account"), "imported when confirmed");
        done = map(statement(web, first, null));
        t.eq("0 Example savings", done.get("added") + " " + done.get("account"), "recognised next time, nothing twice");
        String kept = String.valueOf(web.get("/api/layouts"));
        t.yes(kept.contains("madeupsociety") && !kept.contains("PERSON") && !kept.contains("CORNER") && !kept.contains("292"), "only the layout is remembered");
        statement(web, LayoutTest.pdf(LayoutTest.COLUMNS.replace("800.00 ", "801.00 "), null), null);
        t.eq(400, web.status, "an altered statement of a known kind is refused");
        statement(web, LayoutTest.pdf("Dear reader, this is a letter.", null), null);
        t.eq(400, web.status, "a letter is refused");
        byte[] bare = LayoutTest.pdf(LayoutTest.NEWEST_FIRST.replaceAll("(?m)^Money.*\\n", ""), null);
        Map<String, Object> ask = map(statement(web, bare, null));
        t.eq("400 true", web.status + " " + ask.get("balances"), "asks for balances that are not printed");
        t.eq(true, map(statement(web, bare, "{\"opening\":\"100.00\",\"closing\":\"119.00\"}")).get("learn"), "then checks them");
        done = map(statement(web, bare, "{\"opening\":\"100.00\",\"closing\":\"119.00\",\"account\":\"Example current\",\"country\":\"uk\",\"auto\":false}"));
        t.eq(3L, ((Number) done.get("added")).longValue(), "and imports");
        web.post("/api/import/undo", "{\"id\":" + done.get("import") + "}");
        t.eq(200, web.status, "undone");
        t.eq(3L, ((Number) map(statement(web, bare, "{\"opening\":\"100.00\",\"closing\":\"119.00\",\"account\":\"Example current\",\"country\":\"uk\"}")).get("added")).longValue(),
                "so it can be imported again");
        for (Object l : (List<?>) map(web.get("/api/layouts")).get("layouts"))
            web.post("/api/layout/delete", Json.write(Map.of("key", ((Map<?, ?>) l).get("key"))));
        t.eq(0, ((List<?>) map(web.get("/api/layouts")).get("layouts")).size(), "forgotten");
        // Leave the database as it was for the rest of the suite.
        for (long id = 1; id <= 6; id++) web.post("/api/import/undo", "{\"id\":" + id + "}");

        // A PDF bill, and the question the assistant is asked about it.
        String amazon = java.nio.file.Files.readString(java.nio.file.Path.of("test/fixtures/pdf-bills.txt")).split("(?m)^== ")[1].split("\\r?\\n", 3)[2];
        Store shop = new Store(TestKit.tempDir("agent").resolve("bills.db"));
        var bill = spend.bills.Invoice.read(PdfWords.read(LayoutTest.pdf(amazon, null), ""), java.time.LocalDate.of(2026, 12, 20));
        t.eq("saved", shop.saveBill(bill).get("status"), "a PDF bill is saved");
        var answer = new spend.assistant.PersonalAgent(shop, "x").answer("list_bill_items",
                Map.of("shops", List.of("amazon"), "from", "2026-02-01", "to", "2026-02-28"));
        t.eq("3 £32.97", answer.get("lines_found") + " " + answer.get("total_paid"), "what did I buy from Amazon in February");
        t.yes(answer.get("lines").toString().contains("Example Desk Tidy") && answer.get("lines").toString().contains("2026-02-03"), "with names and the day");
    }
}
