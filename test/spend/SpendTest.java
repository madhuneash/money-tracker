package spend;

import spend.money.*;
import spend.statements.*;
import spend.bills.*;
import spend.phone.*;
import spend.assistant.*;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
import java.util.*;

/** Plain-Java tests using made-up data only. */
public final class SpendTest {
    private static int checks;

    private static void eq(Object expected, Object actual, String what) {
        checks++;
        if (!Objects.equals(expected, actual))
            throw new AssertionError(what + ": expected " + expected + " but was " + actual);
    }

    /** One gift card bought from a friend must not turn the friend's tickets and dinners into gift cards. */
    private static void friendsAndGiftCards(java.nio.file.Path dir) throws Exception {
        Store s = new Store(dir.resolve("friends.db"));
        s.add("Monzo", Csv.parse("01/06/2025,ALEX EXAMPLE card,-40.00\n02/06/2025,ALEX EXAMPLE train,-25.00\n"
                + "03/06/2025,ALEX EXAMPLE dinner,-15.00\n04/06/2025,VOUCHERSTORE,-8.00\n", false));
        java.util.function.Function<String, Map<String, Object>> of = word -> s.linesForPhone().stream()
                .filter(l -> ((String) l.get("description")).contains(word)).findFirst().orElseThrow();
        java.util.function.Function<String, String> id = word -> (String) of.apply(word).get("id");
        java.util.function.Supplier<String> all = () -> of.apply("card").get("category") + ", " + of.apply("train").get("category")
                + ", " + of.apply("dinner").get("category") + ", " + of.apply("VOUCHER").get("category");
        eq("", s.setCategory(id.apply("card"), "Gift cards", "alex example").get("keyword"), "no rule for a person");
        eq("Gift cards, Uncategorised, Uncategorised, Gift cards", all.get(), "one payment marked; the gift card shop files itself");
        s.setCategory(id.apply("train"), "Transport", "alex example");
        eq("Gift cards, Transport, Transport, Gift cards", all.get(), "moving the rest leaves the marked one");
        // A rule from an older phone is dropped, as it is when an older database is opened.
        s.syncWithPhone(List.of(), Map.of("alex example dinner", "Gift cards"), Map.of(), List.of(), List.of(), List.of(), List.of(), Map.of());
        eq("Gift cards, Transport, Transport, Gift cards", all.get(), "an old gift card rule does nothing");
        eq(0L, s.rulesForPhone().stream().filter(r -> "Gift cards".equals(r.get("category"))).count(), "and is removed");
        eq("Gift cards", s.markGift(id.apply("dinner"), true).get("category"), "switched on");
        eq("Transport", s.markGift(id.apply("dinner"), false).get("category"), "switched off: its usual category");
        eq("Uncategorised", s.markGift(id.apply("VOUCHER"), false).get("category"), "even from a gift card shop");
        // Set by hand on the laptop, then changed on the phone: the phone's later word wins.
        eq(0, s.applyGiftActions(List.of(Store.map("kind", "category", "card", id.apply("card"), "label", "Shopping"))).size(), "from the phone");
        eq("Shopping, Transport, Transport, Uncategorised", all.get(), "changed from the phone");
        eq(0, ((List<?>) s.summary("2025-06").get("giftCards")).size(), "no gift cards left");

        // A bill misread as paid by gift card.
        java.util.function.BiFunction<String, String, Map<String, Object>> bill = (shop, day) -> Store.map("shop", shop, "date", day,
                "total", 300L, "tender", "gift", "items", List.of(Store.map("name", "Peas", "quantity", 1, "pence", 300L)));
        s.saveBill(bill.apply("Iceland", "2025-06-09"));
        s.saveBill(bill.apply("Tesco", "2025-06-10"));
        List<Map<String, Object>> phoneCopy = s.linesForPhone().stream().filter(l -> Store.GIFT_ACCOUNT.equals(l.get("account")))
                .map(l -> { Map<String, Object> m = new HashMap<>(l); m.put("source", "laptop"); return m; }).toList();
        String iceland = id.apply("Iceland"), tesco = id.apply("Tesco");
        s.notByGiftCard(iceland, false);
        eq("Awaiting statement", of.apply("Iceland").get("account"), "waits for the bank");
        s.add("Monzo", Csv.parse("09/06/2025,ICELAND FOODS,-3.00\n", false));
        eq(0, s.applyGiftActions(List.of(Store.map("kind", "paid", "payment", tesco, "label", "Cash"),
                Store.map("kind", "paid", "payment", iceland, "label", "Cash"))).size(), "one already settled is no problem");
        eq("Cash", of.apply("Tesco").get("account"), "paid in cash");
        eq(Map.of(iceland, "Awaiting statement", tesco, "Cash"), s.giftMoved(), "told to the phone");
        s.syncWithPhone(phoneCopy, Map.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), Map.of());
        eq(1L, s.linesForPhone().stream().filter(l -> ((String) l.get("description")).toLowerCase().contains("iceland")).count(),
                "a phone still holding the old reading does not bring it back");
    }

    static Map<?, ?> trip(Store s, String name) {
        return ((List<?>) s.trips().get("trips")).stream().map(o -> (Map<?, ?>) o).filter(t -> t.get("name").equals(name)).findFirst().orElseThrow();
    }

    static String names(Map<?, ?> trip, String list) {
        return String.join(", ", ((List<?>) trip.get(list)).stream().map(o -> (String) ((Map<?, ?>) o).get("description")).toList());
    }

    static String paymentId(Store s, String payee) {
        return ((List<?>) s.payments().get("transactions")).stream().map(o -> (Map<?, ?>) o)
                .filter(t -> payee.equals(t.get("description"))).map(t -> (String) t.get("id")).findFirst().orElseThrow();
    }

    static String refusal(java.util.concurrent.Callable<?> work) throws Exception {
        try { work.call(); return ""; } catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    /** Trips: what belongs to one, what is only asked about, the budget, the kinds, the assistant and the phone. */
    static void trips(Path dir) throws Exception {
        Store s = new Store(dir.resolve("trips.db"));
        String csv = """
                Date,Description,Amount
                10/03/2026,MADEUP AIRWAYS,-200.00
                01/06/2026,MADEUP CAFE INNSBRUCK AUT,-20.00
                02/06/2026,GRAND HOTEL INNSBRUCK AUT,-300.00
                03/06/2026,MADEUP GROCER LEEDS GBR,-15.00
                04/06/2026,MADEUP CAFE INNSBRUCK AUT,5.00
                06/06/2026,MADEUP TAXI INNSBRUCK AUT,-12.00
                12/06/2026,MADEUP CAFE PARIS FRA,-9.00
                """;
        s.add("Monzo", Csv.parse(csv, false));
        String before = Json.write(s.summary("2026-06"));
        s.saveTrip("", "Tyrol 2026", "2026-06-01", "2026-06-05", 60000, "hotel:25000,food:5000");
        Map<?, ?> t = trip(s, "Tyrol 2026");
        eq("MADEUP TAXI INNSBRUCK AUT, MADEUP CAFE INNSBRUCK AUT, GRAND HOTEL INNSBRUCK AUT, MADEUP CAFE INNSBRUCK AUT", names(t, "payments"), "payments abroad in its dates, or a day late, are part of it");
        eq("MADEUP GROCER LEEDS GBR", names(t, "maybe"), "one at home is only asked about");
        eq(32700L, t.get("spent"), "a refund comes off");
        eq("[hotel 30000 25000, food 1500 5000, transport 1200 0]", ((List<?>) t.get("kinds")).stream().map(o -> (Map<?, ?>) o).filter(k -> (Long) k.get("payments") > 0)
                .map(k -> k.get("key") + " " + k.get("pence") + " " + k.get("limit")).toList().toString(), "by what it was for, with its limits");
        eq(before, Json.write(s.summary("2026-06")), "a trip changes no other figure");

        String id = (String) t.get("id"), flight = paymentId(s, "MADEUP AIRWAYS"), grocer = paymentId(s, "MADEUP GROCER LEEDS GBR"), hotel = paymentId(s, "GRAND HOTEL INNSBRUCK AUT");
        s.setTripPayments(List.of(flight), id, "");
        eq(52700L, trip(s, "Tyrol 2026").get("spent"), "a flight paid months before, added by hand");
        s.setTripPayments(List.of(grocer), "", "");
        eq("", names(trip(s, "Tyrol 2026"), "maybe"), "not asked about again");
        eq("The amounts do not add up to £300.00.", refusal(() -> { s.setTripPayments(List.of(hotel), id, "hotel:20000,flights:5000"); return 0; }), "a split must add up");
        s.setTripPayments(List.of(hotel), id, "hotel:20000,flights:10000");
        eq("£200.00", s.tripAnswer("my tyrol trip", "hotel").get("total_for_it"), "the assistant: what the hotel cost, of a booking for two things");
        eq("£300.00", s.tripAnswer("Tyrol 2026", "flights").get("total_for_it"), "both flights");
        eq("£73.00", s.tripAnswer("Tyrol", "").get("left_in_budget"), "what is left");
        eq(true, String.valueOf(s.tripAnswer("Tyrol", "activities").get("note")).startsWith("Nothing on this trip is marked as Activities"), "nothing marked is said, not guessed");
        s.saveTrip("", "Tyrol 2025", "2025-06-01", "2025-06-05", 0, "");
        eq(true, String.valueOf(s.tripAnswer("tyrol", "hotel").get("note")).startsWith("More than one trip fits"), "two that fit are asked about");
        eq(true, String.valueOf(s.tripAnswer("Rome", "").get("note")).startsWith("No trip has that name"), "an unknown one too");
        eq(2, ((List<?>) s.tripAnswer("", "").get("trips")).size(), "all of them");

        eq("That budget is too large.", refusal(() -> s.saveTrip("", "Moon 2026", "2026-07-01", "2026-07-02", Long.MAX_VALUE, "")), "a budget too large says so");
        eq("You already have a trip called tyrol 2026.", refusal(() -> s.saveTrip("", "tyrol 2026", "2026-07-01", "2026-07-02", 0, "")), "one name, one trip");
        eq("The last day is before the first.", refusal(() -> s.saveTrip("", "X", "2026-07-02", "2026-07-01", 0, "")), "dates in order");
        eq("Unknown trip.", refusal(() -> { s.setTripPayments(List.of(flight), "abc", ""); return 0; }), "an unknown trip");
        eq("Choose what it was for.", refusal(() -> { s.setTripPayments(List.of(flight), id, "rent"); return 0; }), "an unknown kind");

        // The phone: it gets everything, its newer changes win, and odd ones are skipped.
        Store phone = new Store(dir.resolve("trips-phone.db"));
        phone.add("Monzo", Csv.parse(csv, false));
        phone.mergeTrips(Json.parse(Json.write(s.tripsForPhone())));
        eq(Json.write(s.trips()), Json.write(phone.trips()), "the same on both");
        phone.setTripPayments(List.of(flight), null, "");
        phone.removeTrip((String) trip(phone, "Tyrol 2025").get("id"));
        s.mergeTrips(Json.parse(Json.write(phone.tripsForPhone())));
        eq("1 32700", ((List<?>) s.trips().get("trips")).size() + " " + trip(s, "Tyrol 2026").get("spent"), "removed there, so here; a payment left to the app again");
        s.mergeTrips(Map.of("trips", List.of(Map.of("id", id, "name", "Older", "first", "2026-06-01", "last", "2026-06-05", "budget", 0L, "limits", "", "removed", true, "changed", "2020-01-01T00:00:00Z"),
                Map.of("id", "x"), "y"), "payments", List.of(Map.of("id", hotel, "trip", "", "kind", "rent", "changed", "2099-01-01T00:00:00Z")), "foreign", List.of(Map.of("id", hotel, "currency", "euro", "amount", 5L))));
        eq(32700L, trip(s, "Tyrol 2026").get("spent"), "older and odd changes are skipped");

        // Foreign amounts: beside the payment, and filled in by importing its statement again.
        var plain = new Csv.Row(LocalDate.of(2026, 6, 3), "MADEUP TOWER", -4000, "");
        eq(1, s.add("HSBC credit", List.of(plain)), "imported before amounts were kept");
        eq("MADEUP TOWER", names(trip(s, "Tyrol 2026"), "maybe"), "not known to be abroad");
        eq(0, s.add("HSBC credit", List.of(new Csv.Row(plain.date(), plain.description(), plain.pence(), "", new Trips.Money("EUR", 4600)))), "imported again: nothing twice");
        Map<?, ?> tower = ((List<?>) trip(s, "Tyrol 2026").get("payments")).stream().map(o -> (Map<?, ?>) o).filter(p -> p.get("description").equals("MADEUP TOWER")).findFirst().orElseThrow();
        eq("EUR 4600", ((Map<?, ?>) tower.get("foreign")).get("currency") + " " + ((Map<?, ?>) tower.get("foreign")).get("amount"), "now known, with what was charged");
        s.removeTrip(id);
        eq(0, ((List<?>) s.trips().get("trips")).size(), "removed; its payments stay");
        eq(8, ((List<?>) s.payments().get("transactions")).size(), "every payment is still there");
    }

    public static void main(String[] args) throws Exception {
        // Read once by Java's HTTP client. The phone-link test pins the certificate instead of checking a name.
        System.setProperty("jdk.internal.httpclient.disableHostnameVerification", "true");
        Path dir = Files.createTempDirectory("spend-test");
        Store store = new Store(dir.resolve("spend.db"));

        String monzo = """
                Transaction ID,Date,Name,Amount,Description
                tx1,03/11/2026,Tesco,-23.40,"TESCO STORES, 123"
                tx2,04/11/2026,Netflix,-10.99,NETFLIX
                tx3,05/11/2026,Employer,1000.00,SALARY
                tx4,06/11/2026,Tesco,3.40,refund
                """;
        eq(4, store.add("Monzo", Csv.parse(monzo, false)), "Monzo import");
        eq(0, store.add("Monzo", Csv.parse(monzo, false)), "re-import adds nothing");

        String hsbc = "10/11/2026,LIDL GB LONDON,-12.00\n10/11/2026,LIDL GB LONDON,-12.00\n"
                + "11/11/2026,PAYMENT - THANK YOU,500.00\n12/11/2026,CARD 4111 1111 1111 1111 SHOP,\"-1,200.50\"\n";
        eq(4, store.add("HSBC debit", Csv.parse(hsbc, false)), "same-day duplicates are both kept");
        eq(0, store.add("HSBC debit", Csv.parse(hsbc, false)), "HSBC re-import adds nothing");
        eq(false, raw(dir.resolve("spend.db")).contains("4111"), "card number is not stored");

        Map<String, Object> s = store.summary("2026-11");
        eq(2000L + 1099 + 2400 + 120050, s.get("total"), "total excludes transfer and nets refund");
        eq(100000L, s.get("income"), "income");

        eq(-500L, Csv.parse("01/11/2026,SHOP,5.00\n", true).get(0).pence(), "flipped sign");
        eq(-725L, Csv.parse("Date,Description,Paid out,Paid in\n2026-11-01,X,7.25,\n", false).get(0).pence(), "split columns");
        countries(dir);
        trips(dir);
        regularPayments(dir);
        unusualAndTaxYears(dir);

        eq("Eating out", Categories.categorise("UBER EATS", -1, Map.of()), "Uber Eats");
        eq("Transport", Categories.categorise("UBER TRIP", -1, Map.of()), "Uber");
        eq("Subscriptions", Categories.categorise("Amazon Prime", -1, Map.of()), "Prime");
        eq("Shopping", Categories.categorise("AMZN Mktp", -1, Map.of()), "Amazon");

        List<?> txns = (List<?>) s.get("transactions");
        String id = (String) ((Map<?, ?>) txns.get(0)).get("id");
        store.setCategory(id, "Shopping", "shop");
        store.setBudget("Groceries", 5000);
        Store reloaded = new Store(dir.resolve("spend.db"));
        eq(Json.write(store.summary("2026-11")), Json.write(reloaded.summary("2026-11")), "survives restart");

        for (String m : List.of("08", "09", "10"))
            reloaded.add("Monzo", Csv.parse("04/" + m + "/2026,Spotify,-11.99\n", false));
        eq(1, ((List<?>) reloaded.summary("2026-10").get("recurring")).size(), "monthly payment found");

        String amazon = """
                Order ID,Order Date,Currency,Total Owed,Quantity,Product Name,Order Status,Shipping Address
                A1,2026-05-02T10:00:00Z,GBP,10.00,2,USB cable,Closed,1 Secret Street
                A2,2026-06-03T10:00:00Z,GBP,6.50,1,USB cable,Closed,1 Secret Street
                A3,2026-06-04T10:00:00Z,GBP,9.00,1,Lamp,Cancelled,1 Secret Street
                """;
        eq(2, reloaded.addItems(Receipts.amazon(amazon)), "Amazon items");
        eq(0, reloaded.addItems(Receipts.amazon(amazon)), "Amazon re-import");
        eq(false, raw(dir.resolve("spend.db")).contains("Secret"), "address dropped");
        Map<?, ?> bought = (Map<?, ?>) ((List<?>) reloaded.summary("2026-06").get("items")).get(0);
        eq(650L, bought.get("unit"), "unit price");
        eq(500L, bought.get("previousUnit"), "earlier unit price");
        eq(0L, reloaded.summary("2026-06").get("total"), "items do not add to bank spend");
        eq(1, reloaded.addItems(Receipts.simple("date,store,item,quantity,total\n01/06/2026,Lidl,Milk,2,3.10\n")),
                "simple receipt");
        eq(3L, new Database(dir.resolve("spend.db")).number("SELECT COUNT(*) FROM receipt_items"),
                "items saved");
        eq(2, ((List<?>) new Store(dir.resolve("spend.db")).summary("2026-06").get("items")).size(), "items reload");
        eq("$.a[].price : number", Describe.of("{\"a\":[{\"price\":9876},{\"price\":1}]}"), "JSON layout only");
        eq("CSV without a header row: 3 columns, 1 rows", Describe.of("01/11/2026,SECRET,-1.00\n"), "no data shown");

        Path pdf = dir.resolve("made-up.pdf");
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            document.addPage(page);
            try (var content = new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText("03 Nov 26 Secretshop London 41.27");
                content.endText();
            }
            document.protect(new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                    "owner-test", "user-test", new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            document.save(pdf.toFile());
        }
        eq("99 Nov 99 Xxxxxxxxxx Xxxxxx 99.99", PdfText.mask(PdfText.text(pdf, "user-test")).strip(),
                "protected PDF read and masked");
        byte[] locked = Files.readAllBytes(pdf);
        for (String tried : new String[] {null, "", "not-it"}) {
            try {
                PdfText.text(locked, tried);
                eq("asked for a password", "read", "protected upload with password " + tried);
            } catch (PdfText.NeedsPassword e) {
                eq(tried != null && !tried.isEmpty(), e.getMessage().startsWith("That password did not"),
                        "protected upload with password " + tried + ": asks, or says it was wrong");
            }
        }
        eq(true, PdfText.text(locked, "user-test").contains("Secretshop"), "protected upload opened with its password");

        String statement = """
                Previous Balance 100.00
                New Balance £110.50
                03 Sep 26 01 Sep 26 ))) MADEUP SHOP              TOWN 12.50
                04 Sep 26 03 Sep 26 PAYMENT - THANK YOU 100.00CR
                05 Sep 26 04 Sep 26 OVERSEAS SHOP
                EUR 110.00 @ 1.1000
                1,100.00
                06 Sep 26 05 Sep 26 REFUND SHOP 1,002.00CR
                """;
        var card = HsbcCard.parse(statement);
        eq(4, card.size(), "statement rows");
        eq(-1250L, card.get(0).pence(), "purchase");
        eq("MADEUP SHOP TOWN", card.get(0).description(), "contactless mark removed");
        eq("2026-09-01", card.get(0).date().toString(), "transaction date used");
        eq(10000L, card.get(1).pence(), "CR is money in");
        eq(-110000L, card.get(2).pence(), "amount on a later line");
        String message = "";
        try {
            HsbcCard.parse(statement.replace("12.50", "13.50"));
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("Statement not imported: the rows do not add up to the new balance (out by £1.00).", message,
                "mismatch rejected");

        String current = """
                Opening Balance £100.0 0
                Date Payment type and details £ Paid out £ Paid in £ Balance
                .
                02 Feb 26 DD MADEUP ENERGY
                REF 10.00
                ))) MADEUP SHOP
                TOWN 5.00 85.00
                03 Feb 26 CR MADEUP PAYER 20.00 105.00
                BALANCE CARRIED FORWARD 105.00
                Page footer 1.00
                Date Payment type and details £ Paid out £ Paid in £ Balance
                BALANCE BROUGHT FORWARD 105.00
                04 Feb 26 ATM CASH MADEUP
                BANK@10:00 200.00 95.00 D
                05 Feb 26 BALANCE CARRIED FORWARD 95.00 D
                """;
        eq(true, HsbcCurrent.matches(current), "current account detected");
        eq(false, HsbcCurrent.matches(statement), "card not mistaken for current account");
        var debit = HsbcCurrent.parse(current);
        eq(4, debit.size(), "current account rows");
        eq(-500L, debit.get(1).pence(), "second row of a day");
        eq("2026-02-02", debit.get(1).date().toString(), "date carried down");
        eq(2000L, debit.get(2).pence(), "CR is paid in");
        eq("ATM CASH MADEUP BANK@10:00", debit.get(3).description(), "cash keeps its code");
        eq(10000L, HsbcCurrent.opening(current), "HSBC current account opening balance");
        message = "";
        try {
            HsbcCurrent.parse(current.replace("CR MADEUP PAYER", "BP MADEUP PAYER"));
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("Statement not imported: the rows do not match the printed balance around 2026-02-03 (out by £40.00).",
                message, "wrong direction rejected");

        String monzoPdf = """
                Total outgoings
                -£30.00
                Total deposits +£50.00
                Date Description (GBP) Amount (GBP) Balance
                MADEUP PERSON (Faster Payments) Reference:
                05/03/2026 50.00 70.00
                Dinner
                MADEUP CAFE TOWN GBR
                04/03/2026 Amount: GBP -10.00. Conversion rate: -10.00 20.00
                1.000000.
                MADEUP BANK PAYMENT (Faster
                03/03/2026 -15.00 30.00
                Payments)
                02/03/2026 MADEUP SHOP GBR -5.00 45.00
                Monzo Bank Limited (https://monzo.com) is a company
                Registered office
                """;
        eq(true, MonzoStatement.matches(monzoPdf), "Monzo detected");
        var mz = MonzoStatement.parse(monzoPdf);
        eq(4, mz.size(), "Monzo rows");
        eq("MADEUP PERSON (Faster Payments) Reference: Dinner", mz.get(0).description(), "reference kept");
        eq("MADEUP CAFE TOWN GBR", mz.get(1).description(), "currency note removed");
        eq(-1000L, mz.get(1).pence(), "Monzo amount");
        eq("MADEUP BANK PAYMENT (Faster Payments)", mz.get(2).description(), "wrapped bracket");
        eq("MADEUP SHOP GBR", mz.get(3).description(), "single line row");
        eq(null, mz.get(1).foreign(), "pounds are not a foreign amount");
        var away = MonzoStatement.parse(monzoPdf.replace("Amount: GBP -10.00. Conversion rate: -10.00 20.00", "Amount: EUR -1,011.50. Conversion rate: -10.00 20.00")).get(1);
        eq("EUR 101150 MADEUP CAFE TOWN GBR", away.foreign().currency() + " " + away.foreign().amount() + " " + away.description(), "what the shop charged is kept beside the payee");
        eq(5000L, MonzoStatement.read(monzoPdf).opening(), "Monzo opening balance, before the oldest row");
        for (String broken : List.of(monzoPdf.replace("-5.00 45.00", "-6.00 45.00"),
                monzoPdf.replace("02/03/2026 MADEUP SHOP GBR -5.00 45.00", ""))) {
            message = "";
            try {
                MonzoStatement.parse(broken);
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            eq(true, message.startsWith("Statement not imported"), "bad or missing row rejected");
        }

        Store moves = new Store(dir.resolve("moves.db"));
        moves.add("HSBC debit", Csv.parse("""
                01/04/2026,MADEUP BANK CARD PYMT HSBC,-300.00
                02/04/2026,TESCO STORES,-25.00
                05/04/2026,MONZO MADEUP,-40.00
                """, false));
        moves.add("HSBC Rewards credit card", Csv.parse("03/04/2026,PAYMENT RECEIVED,300.00\n", false));
        moves.add("Monzo", Csv.parse("""
                06/04/2026,MADEUP NAME (Faster Payments),40.00
                02/04/2026,Friend (P2P Payment),25.00
                20/04/2026,MADEUP SHOP,-9.00
                """, false));
        Map<String, Object> april = moves.summary("2026-04");
        eq(2, ((List<?>) april.get("transfers")).size(), "two transfers matched");
        eq(3400L, april.get("total"), "transfers not counted as spend");
        eq(2500L, april.get("income"), "payment from a friend stays income");

        // A repayment to your own card is not spending, even while the card's statement is still to come.
        moves.add("HSBC debit", Csv.parse("""
                28/05/2026,HSBC REWARDS ******1111,-150.00
                28/05/2026,MADEUP REWARDS SHOP,-6.00
                """, false));
        eq(600L, moves.summary("2026-05").get("total"), "card repayment is not spending before the card's statement");
        moves.add("HSBC Rewards credit card", Csv.parse("30/05/2026,PAYMENT RECEIVED,150.00\n", false));
        eq(600L, moves.summary("2026-05").get("total"), "nor after it");
        eq(1, ((List<?>) moves.summary("2026-05").get("transfers")).size(), "and the two are then paired");

        Query q = Query.fromReply("```json\n{\"from\":\"2026-04-01\",\"to\":\"2026-04-30\","
                + "\"categories\":[\"Groceries\"],\"direction\":\"spent\",\"groupBy\":\"month\"}\n```", Categories.ALL);
        eq(2500L, moves.find(q).get("total"), "question total");
        eq(900L, moves.find(Query.fromReply("{\"words\":[\"Madeup Shop\"]}", Categories.ALL)).get("total"), "search by shop");
        for (String bad : List.of("no idea", "{\"categories\":[\"Nonsense\"]}", "{\"unsupported\":\"x\"}")) {
            message = "";
            try {
                Query.fromReply(bad, Categories.ALL);
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            eq(false, message.isEmpty(), "bad reply refused");
        }
        String sent = Assistant.prompt("spend on card 4111 1111 1111 1111", java.time.LocalDate.of(2026, 4, 30), Categories.ALL);
        eq(false, sent.contains("4111"), "numbers masked in the question");
        eq(false, sent.contains("MADEUP"), "no spending data in the prompt");
        App.model = prompt -> "{\"categories\":[\"Groceries\"]}";

        Files.writeString(dir.resolve("old.json"), """
                {"transactions":[{"id":"a","date":"2026-01-05","account":"Monzo","description":"MADEUP",
                "pence":-250,"category":"Health","manual":true}],"rules":{"madeup":"Health"},
                "budgets":{"Health":900}}""");
        String moved = Json.write(new Store(dir.resolve("old.db")).summary("2026-01"));
        eq(true, moved.contains("\"total\":250") && moved.contains("\"budget\":900"), "JSON data migrated");
        eq(moved, Json.write(new Store(dir.resolve("old.db")).summary("2026-01")), "read back from SQLite");
        eq(true, Files.exists(dir.resolve("old.json")), "JSON kept");

        Store own = new Store(dir.resolve("own.db"));
        own.add("Monzo", Csv.parse("""
                01/05/2026,MADEUP GYM 123 LEEDS,-20.00
                08/05/2026,MADEUP GYM 456 YORK,-21.00
                09/05/2026,OTHER PLACE,-5.00
                """, false));
        eq("madeup gym", Store.merchantKey("MADEUP GYM 123 LEEDS"), "payee key");
        eq("tesco", Store.merchantKey("TESCO GBR"), "country code dropped");
        String first = (String) ((Map<?, ?>) ((List<?>) own.summary("2026-05").get("transactions")).get(2)).get("id");
        Map<String, Object> done = own.setCategory(first, "Fitness  club", own.merchantKeyOf(first));
        eq("Fitness club", done.get("category"), "new category");
        eq(1L, done.get("others"), "similar payment grouped");
        own.add("Monzo", Csv.parse("15/05/2026,MADEUP GYM 789,-22.00\n", false));
        Store again = new Store(dir.resolve("own.db"));
        eq(true, again.categories().contains("Fitness club"), "category saved");
        eq(6300L, again.find(Query.fromReply("{\"categories\":[\"Fitness club\"]}", again.categories()))
                .get("total"), "later import joins the group");
        eq("Fitness club", again.setCategory(first, "fitness CLUB", "").get("category"), "no duplicate by capitals");
        message = "";
        try {
            again.setCategory(first, "<b>", "");
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq(false, message.isEmpty(), "unsafe name refused");
        again.removeRule("madeup gym");
        eq(2000L, again.find(Query.fromReply("{\"categories\":[\"Fitness club\"]}", again.categories()))
                .get("total"), "removing a rule releases the others");

        // Subcategories, merchants, views and undoing an import.
        Store tree = new Store(dir.resolve("tree.db"));
        tree.add("Monzo", Csv.parse("01/06/2026,TESCO STORES 1,-10.00\n02/06/2026,Tesco Express,-5.00\n", false),
                "csv", "first.csv");
        tree.add("Monzo", Csv.parse("03/06/2026,DELIVEROO,-7.00\n", false), "csv", "second.csv");
        tree.setBudget("Food", 2000);
        Map<String, Object> june = tree.summary("2026-06");
        Map<?, ?> food = (Map<?, ?>) ((List<?>) june.get("categories")).get(0);
        eq("Food", food.get("name"), "parent listed first");
        eq(2200L, food.get("pence"), "parent includes subcategories");
        eq(2200L, tree.find(Query.fromReply("{\"categories\":[\"Food\"]}", tree.categories())).get("total"),
                "question on a parent");
        Database look = new Database(dir.resolve("tree.db"));
        eq(1500L, look.number("SELECT pence FROM spend_by_merchant_month WHERE merchant = 'Tesco'"),
                "one merchant for both spellings");
        eq(1500L, look.number("SELECT pence FROM spend_by_category_month WHERE category = 'Groceries'"), "view");
        for (String[] bad : new String[][]{{"Food", "Shopping"}, {"Shopping", "Groceries"}, {"Income", "Food"},
                {"Bills", "Bills"}}) {
            message = "";
            try {
                tree.setParent(bad[0], bad[1]);
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            eq(false, message.isEmpty(), "bad grouping refused " + bad[0]);
        }
        tree.setParent("Shopping", "Home life");
        tree.setParent("Eating out", "");
        List<?> imports = (List<?>) june.get("imports");
        eq(2, imports.size(), "imports recorded");
        tree.removeImport((Long) ((Map<?, ?>) imports.get(0)).get("id"));
        eq(1500L, tree.summary("2026-06").get("total"), "import removed");

        // The first SQLite layout is moved into the new one.
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("v1.db"));
             var sql = c.createStatement()) {
            for (String statementSql : List.of(
                    "CREATE TABLE transactions (id TEXT, date TEXT, account TEXT, description TEXT, pence INTEGER, "
                            + "category TEXT, manual INTEGER)",
                    "CREATE TABLE items (id TEXT, date TEXT, store TEXT, name TEXT, quantity INTEGER, pence INTEGER)",
                    "CREATE TABLE rules (keyword TEXT, category TEXT)",
                    "CREATE TABLE budgets (category TEXT, pence INTEGER)",
                    "INSERT INTO transactions VALUES ('a', '2026-01-05', 'Monzo', 'MADEUP', -250, 'Pets', 1)",
                    "INSERT INTO items VALUES ('i', '2026-01-05', 'Lidl', 'Milk', 1, 150)",
                    "INSERT INTO rules VALUES ('madeup', 'Pets')",
                    "INSERT INTO budgets VALUES ('Pets', 900)",
                    "PRAGMA user_version = 1"))
                sql.execute(statementSql);
        }
        String upgraded = Json.write(new Store(dir.resolve("v1.db")).summary("2026-01"));
        eq(true, upgraded.contains("\"total\":250") && upgraded.contains("\"budget\":900")
                && upgraded.contains("\"Milk\"") && upgraded.contains("\"Pets\""), "first layout migrated");
        eq(true, Files.exists(dir.resolve("v1.db.v1.bak")), "old database kept");
        eq(upgraded, Json.write(new Store(dir.resolve("v1.db")).summary("2026-01")), "migrates only once");

        // A refund and a transfer in without the CR code, told apart by their column.
        byte[] columns;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument();
             var bytes = new java.io.ByteArrayOutputStream()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            document.addPage(page);
            var font = new org.apache.pdfbox.pdmodel.font.PDType1Font(
                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA);
            try (var content = new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                // Each line: text at x positions 40, 320 (paid out), 400 (paid in), 480 (balance).
                String[][] lines = {
                        {"Opening Balance 100.00", "", "", ""},
                        {"Date Payment type and details", "£ Paid out", "£ Paid in", "£ Balance"},
                        {"02 Feb 26 VIS MADEUP SHOP", "30.00", "", ""},
                        {"VIS MADEUP SHOP REFUND", "", "5.87", ""},
                        {"TFR MADEUP SAVINGS", "", "4,000.00", "4,075.87"},
                        {"BALANCE CARRIED FORWARD", "", "", "4,075.87"}};
                float[] x = {40, 320, 400, 480};
                for (int line = 0; line < lines.length; line++)
                    for (int column = 0; column < x.length; column++) {
                        if (lines[line][column].isEmpty()) continue;
                        content.beginText();
                        content.setFont(font, 9);
                        content.newLineAtOffset(x[column], 700 - 20 * line);
                        content.showText(lines[line][column]);
                        content.endText();
                    }
            }
            document.save(bytes);
            columns = bytes.toByteArray();
        }
        var byColumn = HsbcCurrent.parse(PdfText.textWithPaidIn(columns));
        eq(List.of(-3000L, 587L, 400000L), byColumn.stream().map(Csv.Row::pence).toList(), "columns decide direction");

        Store merged = new Store(dir.resolve("merged.db"));
        merged.add("HSBC debit", Csv.parse("""
                02/07/2026,MADEUP INSURANCE CARDCO,-400.00
                03/07/2026,SOMEONE SAVINGS,-900.00
                10/08/2026,TESCO,-10.00
                """, false));
        merged.add("HSBC Rewards credit card", Csv.parse("""
                06/07/2026,PAYMENT - THANK YOU,400.00
                07/07/2026,MADEUP SHOP,-30.00
                """, false));
        merged.add("Monzo", Csv.parse("05/07/2026,SOMEONE,900.00\n", false));
        Map<String, Object> all = merged.summary("2026-07");
        List<?> monthly = (List<?>) all.get("overview");
        eq(2, monthly.size(), "one row per month");
        Map<?, ?> july = (Map<?, ?>) monthly.get(1);
        eq(93000L, july.get("spent"), "card bill not counted twice, though predicted as a bill");
        eq(40000L, july.get("moved"), "card bill shown as moved");
        eq(false, ((Map<?, ?>) ((Map<?, ?>) monthly.get(0)).get("accounts")).containsKey("Monzo"),
                "missing account shows as missing");
        List<?> suspects = (List<?>) all.get("suspects");
        eq(2, suspects.size(), "mirrored amounts listed for checking");
        merged.setCategory((String) ((Map<?, ?>) suspects.get(0)).get("id"), "Transfer", "");
        Map<String, Object> after = merged.summary("2026-07");
        eq(3000L, after.get("total"), "marking one side settles both");
        eq(0, ((List<?>) after.get("suspects")).size(), "nothing left to check");

        Store worth = new Store(dir.resolve("worth.db"));
        worth.setBalance("Madeup savings", "asset", 100000);
        worth.setBalance("madeup SAVINGS", "asset", 120000);
        worth.setBalance("Loan", "liability", 50000);
        worth.setGoal("Holiday", 200000, 50000, "2027-06-01");
        Map<String, Object> kept = new Store(dir.resolve("worth.db")).summary("");
        eq(2, ((List<?>) kept.get("balances")).size(), "same name updates, not duplicates");
        eq(1, ((List<?>) kept.get("goals")).size(), "goal kept");
        for (Callable bad : new Callable[]{() -> worth.setBalance("X", "other", 1),
                () -> worth.setBalance("", "asset", 1), () -> worth.setBalance("X", "asset", -1),
                () -> worth.setGoal("X", 0, 0, ""), () -> worth.removeGoal("Nothing")}) {
            message = "";
            try {
                bad.run();
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            eq(false, message.isEmpty(), "bad balance or goal refused");
        }
        worth.removeBalance("Loan");
        worth.removeGoal("holiday");
        eq(0, ((List<?>) worth.summary("").get("goals")).size(), "goal removed");

        Store saver = new Store(dir.resolve("saver.db"));
        StringBuilder csv = new StringBuilder();
        for (String m : List.of("01", "02", "03"))
            csv.append("02/" + m + "/2026,Netflix,-10.99\n05/" + m + "/2026,DELIVEROO,-30.00\n");
        csv.append("02/04/2026,Netflix,-12.99\n10/04/2026,MADEUP OVERDRAFT FEE,-8.00\n");
        for (int day = 11; day < 16; day++) csv.append(day + "/04/2026,DELIVEROO,-25.00\n");
        saver.add("Monzo", Csv.parse(csv.toString(), false));
        saver.setBudget("Eating out", 5000);
        String text = Json.write(saver.facts("2026-04"));
        for (String part : List.of("over budget: £125.00 against £50.00", "above your recent monthly average of £30.00",
                "£8.00 in fees", "5 times, £125.00", "rose from £10.99 to £12.99"))
            eq(true, text.contains(part), "fact: " + part);
        Map<String, Object> reviewed = Advice.review(saver, "2026-04", prompt -> "{\"overview\":\"Start with takeaways.\","
                + "\"tips\":[{\"fact\":1,\"tip\":\"Cook at home more.\"},{\"fact\":2,\"tip\":\"Save £50 now.\"},"
                + "{\"fact\":99,\"tip\":\"Nothing.\"}]}");
        List<?> reviewedFacts = (List<?>) reviewed.get("facts");
        eq("Cook at home more.", ((Map<?, ?>) reviewedFacts.get(0)).get("tip"), "tip attached");
        eq(null, ((Map<?, ?>) reviewedFacts.get(1)).get("tip"), "tip with a figure dropped");
        eq("Start with takeaways.", reviewed.get("overview"), "overview");
        Map<String, Object> without = Advice.review(saver, "2026-04", prompt -> {
            throw new IllegalArgumentException("model off.");
        });
        eq("No suggestions: model off.", without.get("note"), "facts shown without the model");
        eq(false, ((List<?>) without.get("facts")).isEmpty(), "facts kept");

        Store points = older(dir.resolve("points.db"));
        points.add("HSBC debit", Csv.parse("""
                01/05/2026,HSBC UK PWR Thank You,25.00
                02/05/2026,VoucherStoreUK Hemel Hempste,-100.00
                03/05/2026,HSBC MADEUP THING 12,-7.00
                """, false));
        Map<String, Object> may = points.summary("2026-05");
        eq(2500L, may.get("income"), "reward points are income");
        eq(700L, may.get("total"), "buying a voucher is not yet spending");
        eq(true, Json.write(may).contains("Gift cards"), "gift card category");
        List<?> unsure = (List<?>) may.get("suspects");
        eq(1, unsure.size(), "recognised cases are not asked about");
        eq("hsbc madeup thing", ((Map<?, ?>) unsure.get(0)).get("match"), "narrow match text");
        points.setCategory((String) ((Map<?, ?>) unsure.get(0)).get("id"), "Shopping", "hsbc madeup thing");
        eq(0, ((List<?>) points.summary("2026-05").get("suspects")).size(), "expense choice settles it");

        Map<?, ?> voucher = (Map<?, ?>) ((List<?>) points.summary("2026-05").get("giftCards")).get(0);
        String voucherId = (String) voucher.get("id");
        eq(12500L, voucher.get("face"), "value assumed at 20% off");
        eq(true, voucher.get("assumed"), "marked as assumed");
        eq(true, Json.write(new PersonalAgent(points, "t".repeat(40)).answer("gift_cards", Map.of())).contains("an estimate"), "the assistant is told the value is an estimate");
        points.useGiftCard(voucherId, "2026-06-10", "Kettle, Argos", 5000, "Electronics & home");
        Map<String, Object> june2 = points.summary("2026-06");
        eq(5000L, june2.get("total"), "use counts at its full value");
        voucher = (Map<?, ?>) ((List<?>) june2.get("giftCards")).get(0);
        eq(7500L, voucher.get("left"), "balance left");
        eq(1000L, voucher.get("saved"), "saving on the purchase");
        for (Callable bad : new Callable[]{
                () -> points.useGiftCard(voucherId, "2026-06-11", "TV", 999999, "Shopping"),
                () -> points.useGiftCard(voucherId, "2026-04-01", "Early", 100, "Shopping"),
                () -> points.useGiftCard(voucherId, "2026-06-11", "Odd", 100, "Income"),
                () -> points.setGiftCard(voucherId, 4999, ""), // less than was already bought with it
                () -> points.setCategory(voucherId, "Shopping", "")}) {
            message = "";
            try {
                bad.run();
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            eq(false, message.isEmpty(), "bad gift voucher action refused");
        }
        points.useGiftCard(voucherId, "2026-06-12", "Toaster, Currys", 7500, "Electronics & home");
        Store reopened = new Store(dir.resolve("points.db"));
        eq(12500L, reopened.summary("2026-06").get("total"), "whole card counts at its value");
        voucher = (Map<?, ?>) ((List<?>) reopened.summary("2026-06").get("giftCards")).get(0);
        eq(0L, voucher.get("left"), "voucher used up");
        eq(2500L, voucher.get("saved"), "total saved");
        // The assistant reads the cards: the newest one, the newest purchase with one, and what is left.
        PersonalAgent cardAgent = new PersonalAgent(reopened, "t".repeat(40));
        String cardText = Json.write(cardAgent.answer("gift_cards", Map.of()));
        eq(true, cardText.contains("\"last_card_bought\":{\"bought\":\"2026-05-02\"") && cardText.contains("\"paid\":\"£100.00\""), "the newest card " + cardText);
        eq(true, cardText.contains("\"last_purchase_with_a_card\":{\"date\":\"2026-06-12\",\"shop\":\"Toaster, Currys\",\"amount\":\"£75.00\""), "the newest purchase " + cardText);
        eq(true, cardText.contains("\"cards_not_named_yet\":1") && cardText.contains("\"money_left_on_them\":\"£0.00\""), "what is still to add " + cardText);
        eq(true, Json.write(cardAgent.answer("gift_cards", Map.of("with_money_left", true))).contains("No gift card matches"), "none with money left");
        eq(true, Json.write(cardAgent.answer("gift_cards", Map.of("shops", List.of("currys")))).contains("\"cards_found\":1"), "found by where it was used");
        eq(true, Json.write(cardAgent.answer("gift_cards", Map.of("shops", List.of("tesco")))).contains("\"cards_found\":0"), "another shop finds nothing");
        reopened.setGiftCard(voucherId, 12500, "Argos gift card", "IOC-10001-1000001");
        cardText = Json.write(cardAgent.answer("gift_cards", Map.of()));
        eq(true, cardText.contains("\"card\":\"Argos gift card\",\"named\":true") && cardText.contains("\"cards_not_named_yet\":0"), "named after a screenshot " + cardText);
        eq(false, cardText.contains("IOC-10001-1000001"), "its order number is not given out");
        reopened.undoGiftUse((String) ((Map<?, ?>) ((List<?>) voucher.get("uses")).get(1)).get("id"));
        eq(5000L, reopened.summary("2026-06").get("total"), "undo removes the spend");

        Store edit = new Store(dir.resolve("edit.db"));
        edit.add("Monzo", Csv.parse("01/05/2026,MADEUP CLUB,-9.00\n02/05/2026,OTHER VENUE,-4.00\n", false));
        String clubId = (String) ((Map<?, ?>) ((List<?>) edit.summary("2026-05").get("transactions")).get(1)).get("id");
        edit.setCategory(clubId, "Entertainment", "madeup club");
        edit.changeRule("madeup club", "other venue", "Health");
        String changedRules = Json.write(edit.summary("2026-05").get("rules"));
        eq(true, changedRules.contains("other venue") && changedRules.contains("Health") && !changedRules.contains("madeup club"),
                "rule changed");
        eq(400L, edit.find(Query.fromReply("{\"categories\":[\"Health\"]}", edit.categories())).get("total"),
                "changed rule applies");
        message = "";
        try {
            edit.changeRule("no such rule", "abc", "Health");
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("Unknown rule.", message, "unknown rule refused");

        Store abroad = new Store(dir.resolve("abroad.db"));
        abroad.add("HSBC debit", Csv.parse("""
                01/05/2026,EMPLOYER PAY,3000.00
                02/05/2026,REMITLY MADEUP,-500.00
                03/05/2026,MADEUP SENDER,-200.00
                04/05/2026,TESCO,-50.00
                """, false));
        String senderId = (String) ((Map<?, ?>) ((List<?>) abroad.summary("2026-05").get("transactions")).get(1))
                .get("id");
        abroad.setCategory(senderId, "Sent to India", "madeup sender");
        Map<?, ?> row = (Map<?, ?>) ((List<?>) abroad.summary("2026-05").get("overview")).get(0);
        eq(70000L, row.get("india"), "money sent to India");
        eq(5000L, row.get("spent"), "India is not UK expense");
        eq(300000L, row.get("income"), "income unchanged");
        eq(0L, row.get("moved"), "India is not an own-account transfer");
        eq(70000L, abroad.find(Query.fromReply("{\"categories\":[\"Sent to India\"]}", abroad.categories()))
                .get("total"), "asking about India");

        Store same = new Store(dir.resolve("same.db"));
        same.add("Monzo", Csv.parse("""
                01/05/2026,TESCO EXPRESS LEEDS,-3.00
                02/05/2026,TESCO STORES YORK,-4.00
                03/05/2026,Tesco,-5.00
                04/05/2026,IAP WWW.PERKSATWORK.COM LONDON LND,-80.00
                """, false));
        Map<String, Object> start = same.summary("2026-05");
        eq(1, ((List<?>) start.get("giftCards")).size(), "PerksAtWork is a gift card");
        eq(1200L, start.get("total"), "gift card purchase not yet spending");
        List<?> rows = (List<?>) start.get("transactions");
        String stores = (String) ((Map<?, ?>) rows.get(2)).get("id"), plain = (String) ((Map<?, ?>) rows.get(1)).get("id");
        same.setCategory(stores, "Household", "tesco stores"); // a hand choice and a narrow rule
        eq("tesco", same.merchantKeyOf(plain), "shop name groups all branches");
        eq(2L, same.setCategory(plain, "Work lunches", same.merchantKeyOf(plain)).get("others"),
                "every similar payment follows");
        eq(1200L, same.find(Query.fromReply("{\"categories\":[\"Work lunches\"]}", same.categories())).get("total"),
                "including ones set earlier");

        Map<String, Object> read = Screenshot.details("Currys eGift Card\nValue £125.00\nPay £100\n"
                + "Card 6339 1234 5678 9012 345\nPIN 4821");
        eq("Currys", read.get("shop"), "shop from text");
        eq(List.of(12500L, 10000L), read.get("amounts"), "only pound amounts");
        eq(false, Json.write(read).contains("6339") || Json.write(read).contains("4821"), "no card number or PIN kept");

        eq(List.of(10000L, 2500L, 750L), Screenshot.details("Card value EIOO.OO f25 E7.50 Ell Illness").get("amounts"),
                "misread pound signs and digits");
        eq(List.of(10000L), Screenshot.details("Card value El 00.00").get("amounts"), "split leading one");
        eq(List.of(1900L), Screenshot.details("El 9.00").get("amounts"), "split before one digit");

        // A made-up screenshot through the real Windows text reader.
        var picture = new java.awt.image.BufferedImage(900, 400, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g = picture.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 900, 400);
        g.setColor(java.awt.Color.BLACK);
        g.setFont(new java.awt.Font("Arial", java.awt.Font.PLAIN, 48));
        g.drawString("Argos Gift Card", 60, 100);
        g.drawString("Card value £50.00", 60, 200);
        g.dispose();
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(picture, "png", png);
        Map<String, Object> scanned = Screenshot.read(png.toByteArray());
        eq("Argos", scanned.get("shop"), "shop read from the image");
        eq(List.of(5000L), scanned.get("amounts"), "value read from the image");
        message = "";
        try {
            Screenshot.read("not an image at all".getBytes());
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("Choose a PNG or JPEG screenshot.", message, "other files refused");

        // A made-up purchase history, laid out like the real one: light text on a dark background.
        var history = new java.awt.image.BufferedImage(720, 900, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var h = history.createGraphics();
        h.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        String[][] made = {{"Iceland", "23/11/2025 15:44", "IOC-11111-22222221", "£10.00"},
                {"B&M", "18/11/2025 16:41", "IOC-11111-22222222", "£19.00"},
                {"B&M", "9/11/2025 15:43", "IOC-11111-22222223", "£20.00"},
                {"Iceland", "9/11/2025 15:26", "IOC-11111-22222224", "£10.00"}};
        for (int i = 0; i < made.length; i++) {
            int top = i * 220;
            h.setColor(new java.awt.Color(44, 44, 44));
            h.fillRect(0, top + 10, 720, 190);
            h.setColor(java.awt.Color.WHITE);
            h.setFont(new java.awt.Font("Arial", java.awt.Font.BOLD, 36));
            h.drawString(made[i][0], 96, top + 80);
            h.drawString(made[i][3], 510, top + 144);
            h.setColor(new java.awt.Color(200, 200, 200));
            h.setFont(new java.awt.Font("Arial", java.awt.Font.PLAIN, 28));
            h.drawString(made[i][1], 440, top + 70);
            h.drawString(made[i][2], 32, top + 142);
        }
        h.dispose();
        var historyPng = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(history, "png", historyPng);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> listed = (List<Map<String, Object>>) Screenshot.read(historyPng.toByteArray())
                .get("entries");
        eq(List.of("2025-11-23", "2025-11-18", "2025-11-09", "2025-11-09"),
                listed.stream().map(e -> e.get("date")).toList(), "history dates");
        eq(List.of(1000L, 1900L, 2000L, 1000L), listed.stream().map(e -> e.get("pence")).toList(), "values");

        // Shop and order number, when the reader does see them.
        var one = Screenshot.entries(List.of(new Screenshot.Line(120, 96, "B&M"),
                new Screenshot.Line(120, 440, "9/1 1/2025 15•43"), new Screenshot.Line(190, 32, "IOC-11111-2222222O"),
                new Screenshot.Line(190, 510, "E20.OO")));
        eq(new Screenshot.Entry(java.time.LocalDate.of(2025, 11, 9), "B&M", 2000, "IOC-11111-22222220"), one.get(0),
                "one history card");
        for (var e : listed) e.put("ref", "IOC-11111-3333333" + listed.indexOf(e));

        Store perks = new Store(dir.resolve("perks.db"));
        perks.add("HSBC debit", Csv.parse("""
                24/11/2025,IAP WWW.PERKSATWORK.COM LONDON,-10.00
                19/11/2025,IAP WWW.PERKSATWORK.COM LONDON,-19.00
                10/11/2025,IAP WWW.PERKSATWORK.COM LONDON,-20.00
                10/11/2025,IAP WWW.PERKSATWORK.COM LONDON NW,-10.00
                """, false));
        perks.matchGiftEntries(listed);
        eq(List.of(1000L, 1900L, 2000L, 1000L), listed.stream().map(e -> e.get("paid")).toList(),
                "each card matched to its payment");
        for (var e : listed)
            perks.setGiftCard((String) e.get("card"), (Long) e.get("pence"), e.get("shop") + " gift card",
                    (String) e.get("ref"));
        for (var e : listed) {
            e.remove("card");
            e.remove("paid");
        }
        perks.matchGiftEntries(listed);
        eq(true, listed.stream().allMatch(e -> Boolean.TRUE.equals(e.get("saved"))), "same screenshot not added twice");
        for (var e : listed) {
            e.put("ref", "");
            e.remove("saved");
        }
        perks.add("HSBC debit", Csv.parse("11/11/2025,IAP WWW.PERKSATWORK.COM SPARE,-10.00\n", false));
        perks.matchGiftEntries(listed);
        eq(true, listed.stream().allMatch(e -> Boolean.TRUE.equals(e.get("saved")) && e.get("card") == null),
                "recognised without order numbers, spare payment not taken");

        Store twice = new Store(dir.resolve("twice.db"));
        twice.add("HSBC debit", Csv.parse("""
                01/05/2026,MADEUP ONE,-100.00
                02/05/2026,REMITLY MADEUP,-50.00
                03/05/2026,WISE MADEUP,-70.00
                """, false));
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("twice.db"));
             var sql = c.createStatement()) {
            // As left behind by the earlier version: a second, ordinary spending category.
            sql.execute("INSERT INTO categories (name, kind, built_in) VALUES ('To India', 'spend', 0)");
            sql.execute("UPDATE transactions SET categorised_by = 'user', category_id = "
                    + "(SELECT id FROM categories WHERE name = 'To India') WHERE description = 'MADEUP ONE'");
        }
        Store merged2 = new Store(dir.resolve("twice.db"));
        Map<String, Object> may3 = merged2.summary("2026-05");
        Map<?, ?> row3 = (Map<?, ?>) ((List<?>) may3.get("overview")).get(0);
        eq(15000L, row3.get("india"), "both India categories counted together");
        eq(7000L, row3.get("spent"), "no longer in UK expense");
        eq(false, merged2.categories().contains("To India"), "duplicate category gone");
        eq(true, Files.exists(dir.resolve("twice.db.before-india-merge.bak")), "copy kept");
        eq(1, ((List<?>) may3.get("suspects")).size(), "likely remittance listed to check");
        String wise = (String) ((Map<?, ?>) ((List<?>) may3.get("suspects")).get(0)).get("id");
        eq("Sent to India", merged2.setCategory(wise, "to india", "").get("category"), "typed variants join it");

        Store dated = new Store(dir.resolve("dated.db"));
        dated.add("HSBC debit", Csv.parse("""
                05/10/2025,IAP WWW.PERKSATWORK.COM LONDON,-10.00
                19/10/2025,IAP WWW.PERKSATWORK.COM LONDON,-10.00
                09/11/2025,IAP WWW.PERKSATWORK.COM LONDON,-20.00
                09/11/2025,VoucherStoreUK Hemel,-9.00
                """, false));
        List<Map<String, Object>> cut = new ArrayList<>();
        for (String[] made2 : new String[][]{{"2025-10-05", "1000"}, {"2025-10-19", "0"}, {"2025-11-09", "200000"}})
            cut.add(Store.map("date", made2[0], "shop", "Iceland", "pence", Long.parseLong(made2[1]), "ref", ""));
        dated.matchGiftEntries(cut);
        eq(List.of(1000L, 1000L, 2000L), cut.stream().map(e -> e.get("paid")).toList(), "matched by date");
        eq(List.of(1000L, 1000L, 2000L), cut.stream().map(e -> e.get("pence")).toList(),
                "missing and misread values estimated");
        eq(Arrays.asList(null, true, true), cut.stream().map(e -> e.get("estimated")).toList(), "estimates marked");
        eq(1, Screenshot.entries(List.of(new Screenshot.Line(120, 440, "9/11/2025 15:43"))).size(),
                "card with unreadable value still listed");

        Store short2 = new Store(dir.resolve("short.db"));
        short2.add("HSBC Rewards credit card", Csv.parse("""
                02/05/2026,PERKS AT WORK LONDON,-50.00
                03/05/2026,IAP WWW.PERKSATWORK.COM LONDON,-25.00
                """, false));
        List<?> both = (List<?>) short2.summary("2026-05").get("giftCards");
        eq(2, both.size(), "both wordings are gift cards");
        eq(5000L, ((Map<?, ?>) both.get(1)).get("face"), "full price, no discount assumed");
        eq(false, ((Map<?, ?>) both.get(1)).get("assumed"), "value is known");
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("short.db"));
             var sql = c.createStatement()) {
            // As left by an earlier rule of yours.
            sql.execute("DELETE FROM done_once");
            sql.execute("INSERT INTO category_rules SELECT 'perks at', id FROM categories WHERE name = 'Groceries'");
        }
        Store back = new Store(dir.resolve("short.db"));
        eq(2, ((List<?>) back.summary("2026-05").get("giftCards")).size(), "returned to gift cards");
        eq(0L, back.summary("2026-05").get("total"), "not counted until used");

        Store wow = new Store(dir.resolve("wow.db"));
        wow.add("HSBC Rewards credit card", Csv.parse("10/07/2025,IAP WWW.PERKSATWORK.COM LONDON,-60.20\n", false));
        List<Map<String, Object>> amazonCard = new ArrayList<>(List.of(
                Store.map("date", "2025-07-10", "shop", "Amazon", "pence", 6200L, "ref", "")));
        wow.matchGiftEntries(amazonCard);
        eq(6200L, amazonCard.get(0).get("pence"), "value above the payment kept");
        eq(true, amazonCard.get(0).get("partPoints"), "marked part points");
        wow.addPointsCard("2025-09-20", 970, "Iceland gift card", "IOC-11111-44444444");
        wow.addPointsCard("2025-09-20", 970, "Iceland gift card", "");
        Map<String, Object> sept = wow.summary("2025-09");
        eq(3, ((List<?>) sept.get("giftCards")).size(), "points cards listed");
        eq(0L, sept.get("total"), "points cards cost nothing");
        String pointsId = (String) ((Map<?, ?>) ((List<?>) sept.get("giftCards")).get(0)).get("id");
        wow.useGiftCard(pointsId, "2025-09-20", "Iceland", 970, "Groceries");
        eq(970L, wow.summary("2025-09").get("total"), "using one counts at its value");
        List<Map<String, Object>> again2 = new ArrayList<>(List.of(
                Store.map("date", "2025-09-20", "shop", "Iceland", "pence", 970L, "ref", "IOC-11111-44444444")));
        wow.matchGiftEntries(again2);
        eq(true, again2.get(0).get("saved"), "not added twice");
        for (Callable bad : new Callable[]{() -> wow.removePointsCard(pointsId),
                () -> wow.addPointsCard("2025-09-20", 970, "Iceland gift card", "IOC-11111-44444444"),
                () -> wow.removePointsCard("nothing")}) {
            message = "";
            try {
                bad.run();
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            eq(false, message.isEmpty(), "bad points card action refused");
        }

        Store later = new Store(dir.resolve("later.db"));
        later.add("HSBC Rewards credit card", Csv.parse("10/11/2026,TESCO STORES,-30.00\n", false));
        later.add("HSBC debit", Csv.parse("12/11/2026,MADEUP,-1.00\n", false));
        List<Map<String, Object>> future = new ArrayList<>(List.of(
                Store.map("date", "2026-11-20", "shop", "Iceland", "pence", 1800L, "ref", "IOC-11111-55555555"),
                Store.map("date", "2026-11-05", "shop", "Iceland", "pence", 970L, "ref", "")));
        later.matchGiftEntries(future);
        later.holdPending(future);
        eq(true, future.get(0).get("pending"), "card after the statement waits");
        eq(null, future.get(1).get("pending"), "covered card does not wait");
        later.holdPending(future);
        eq(1, ((List<?>) later.summary("2026-11").get("pendingCards")).size(), "held once");
        later.add("HSBC Rewards credit card", Csv.parse("20/11/2026,PERKS AT WORK,-18.00\n", false));
        Map<String, Object> arrived = later.summary("2026-11");
        eq(0, ((List<?>) arrived.get("pendingCards")).size(), "matched when the statement came");
        eq("Iceland gift card", ((Map<?, ?>) ((List<?>) arrived.get("giftCards")).get(0)).get("label"), "card named");

        List<Map<String, Object>> due = later.remindersOn(java.time.LocalDate.of(2026, 12, 12));
        eq(true, Json.write(due).contains("HSBC debit statement"), "monthly reminder on the same day");
        eq(false, Json.write(due).contains("credit card statement"), "not before it is due");
        later.weeklyDone();
        eq(false, Json.write(later.remindersOn(java.time.LocalDate.now().plusDays(6))).contains("This week"),
                "weekly reminder quiet after done");
        eq(true, Json.write(later.remindersOn(java.time.LocalDate.now().plusDays(7))).contains("This week"),
                "weekly reminder returns");

        List<?> shopping = (List<?>) arrived.get("groceries");
        String tescoId = (String) ((Map<?, ?>) shopping.get(0)).get("id");
        java.time.LocalDate any = java.time.LocalDate.of(2026, 11, 10);
        later.setItems(tescoId, List.of(new Receipts.Line(any, "", "Milk", 2, 300, ""),
                new Receipts.Line(any, "", "Bread", 1, 0, "")), false);
        Map<String, Object> withItems = later.summary("2026-11");
        eq(2, ((List<?>) ((Map<?, ?>) ((List<?>) withItems.get("groceries")).get(0)).get("items")).size(), "items kept");
        eq(arrived.get("total"), withItems.get("total"), "items do not change spending");
        message = "";
        try {
            later.setItems(tescoId, List.of(new Receipts.Line(any, "", "TV", 1, 5000, "")), false);
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("The items add up to more than the £30.00 paid.", message, "items cannot exceed the payment");
        later.setItems(tescoId, List.of(), true);
        Map<?, ?> skipped = (Map<?, ?>) ((List<?>) later.summary("2026-11").get("groceries")).get(0);
        eq(true, skipped.get("unknown"), "kept as expense, items unknown");

        // A made-up bill, drawn and read by the real Windows reader.
        var paper = new java.awt.image.BufferedImage(800, 900, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var ink = paper.createGraphics();
        ink.setColor(java.awt.Color.WHITE);
        ink.fillRect(0, 0, 800, 900);
        ink.setColor(java.awt.Color.BLACK);
        ink.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        ink.setFont(new java.awt.Font("Arial", java.awt.Font.PLAIN, 34));
        String[][] receipt = {{"TESCO", ""}, {"Whole Milk", "1.65"}, {"Brown Bread", "1.20"}, {"Free Range Eggs", "2.75"},
                {"Clubcard saving", "-0.50"}, {"Bananas", "0.95"}, {"TOTAL", "6.05"}, {"VISA CARD", "6.05"},
                {"10/11/2026 18:22", ""}};
        for (int i = 0; i < receipt.length; i++) {
            ink.drawString(receipt[i][0], 60, 80 + i * 70);
            ink.drawString(receipt[i][1], 600, 80 + i * 70);
        }
        ink.dispose();
        var photo = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(paper, "png", photo);
        Map<String, Object> bill = Bill.read(photo.toByteArray());
        eq("Tesco", bill.get("shop"), "bill shop");
        eq("2026-11-10", bill.get("date"), "bill date");
        eq(605L, bill.get("total"), "bill total");
        List<?> billItems = (List<?>) bill.get("items");
        eq(4, billItems.size(), "items without totals or card lines: " + billItems);
        eq(605L, billItems.stream().mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum(),
                "prices add up, saving taken off: " + billItems);

        var typed = Bill.parse(List.of(new Screenshot.Line(10, 5, "Yoghurt"), new Screenshot.Line(12, 300, "£3.OO"),
                new Screenshot.Line(50, 5, "2 x 1.50"), new Screenshot.Line(50, 300, "3.00"),
                new Screenshot.Line(90, 5, "Subtotal"), new Screenshot.Line(90, 300, "3.00")));
        eq(1, ((List<?>) typed.get("items")).size(), "quantity line joins its item");
        eq(2, ((Map<?, ?>) ((List<?>) typed.get("items")).get(0)).get("quantity"), "quantity read");

        // Pieces as the reader returns them for a till receipt with prices broken apart.
        List<Screenshot.Line> till = new ArrayList<>();
        String[][] pieces = {{"415", "42", "Plums 0080111"}, {"415", "597", "0.99 A"}, {"448", "118", "Fruit Reward"},
                {"445", "614", "-0.99"}, {"475", "41", "Frozen Prawns2"}, {"477", "380", "x"}, {"475", "411", "Q. 89"},
                {"475", "597", "5."}, {"475", "628", "78 A"}, {"505", "42", "Berry Mix"}, {"505", "597", "2."},
                {"505", "628", "99 A"}, {"535", "40", "Milk 4PT"}, {"535", "598", "1."}, {"535", "628", "55 A"},
                {"744", "41", "Garlic 0082999"}, {"745", "350", "2"}, {"747", "380", "x"}, {"752", "446", ". 37"},
                {"745", "597", "0."}, {"745", "628", "74 A"}, {"775", "40", "Melon 0080222"}, {"775", "597", "5."},
                {"775", "628", "72 A"}, {"805", "72", "5.252 kg @ El .09/kg"}, {"865", "40", "TOTAL"},
                {"865", "581", "16.78"}, {"1046", "40", "TRNS NO: 05/02/78"}, {"985", "41", "Date: 07/06/25"}};
        for (String[] p : pieces)
            till.add(new Screenshot.Line(Integer.parseInt(p[0]), Integer.parseInt(p[1]), p[2]));
        Map<String, Object> lidl = Bill.parse(till);
        eq("2025-06-07", lidl.get("date"), "believable date only");
        eq(1678L, lidl.get("total"), "till total");
        eq(List.of("Plums 1 0", "Frozen Prawns 2 578", "Berry Mix 1 299", "Milk 4PT 1 155", "Garlic 2 74",
                        "Melon 1 572"),
                ((List<?>) lidl.get("items")).stream().map(i -> ((Map<?, ?>) i).get("name") + " "
                        + ((Map<?, ?>) i).get("quantity") + " " + ((Map<?, ?>) i).get("pence")).toList(),
                "till rows");

        // A made-up order page from a shop's app: names above "Qty", the date in words, and other dates to ignore.
        Map<String, Object> order = Bill.parse(Bill.level(List.of(
                new Screenshot.Line(279, 51, "Order number: 1000000001"),
                new Screenshot.Line(359, 51, "Purchased: 14 Mar 2026"),
                new Screenshot.Line(553, 50, "Delivered on Mon 16 Mar"),
                new Screenshot.Line(690, 296, "Garden Chair Deluxe"),
                new Screenshot.Line(763, 300, "Folding Green"),
                new Screenshot.Line(817, 298, "1234567"),
                new Screenshot.Line(888, 873, "£40.00"),
                new Screenshot.Line(892, 298, "Oty:1"),
                new Screenshot.Line(1000, 296, "Seat Cushion"),
                new Screenshot.Line(1060, 298, "7654321"),
                new Screenshot.Line(1130, 873, "£12.50"),
                new Screenshot.Line(1134, 298, "Qty: 2"),
                new Screenshot.Line(1245, 52, "Return window closed on Tue 14 Apr"),
                new Screenshot.Line(1343, 51, "Read return policy"),
                new Screenshot.Line(1701, 50, "Order summary"),
                new Screenshot.Line(1845, 434, "VISA Visa Card ending 0000"),
                new Screenshot.Line(1847, 51, "Card:"),
                new Screenshot.Line(1928, 51, "Subtotal:"),
                new Screenshot.Line(1928, 876, "£52.50"),
                new Screenshot.Line(1993, 49, "Delivery"),
                new Screenshot.Line(1999, 939, "Free"),
                new Screenshot.Line(2068, 50, "Total:"),
                new Screenshot.Line(2068, 873, "£52.50"),
                new Screenshot.Line(2224, 490, "Trolley"),
                new Screenshot.Line(2228, 686, "Wishlist"))));
        eq("2026-03-14 Argos 5250 card", order.get("date") + " " + order.get("shop") + " " + order.get("total") + " " + order.get("tender"), "order page");
        eq(List.of("Garden Chair Deluxe Folding Green 1 4000", "Seat Cushion 2 1250"),
                ((List<?>) order.get("items")).stream().map(i -> ((Map<?, ?>) i).get("name") + " "
                        + ((Map<?, ?>) i).get("quantity") + " " + ((Map<?, ?>) i).get("pence")).toList(), "order page items");
        for (String[] d : new String[][] {
                {"Order placed 4 February 2026", "2026-02-04"},
                {"Ordered on Feb 4, 2026", "2026-02-04"},
                {"Order placed|3rd March 2026", "2026-03-03"},
                {"Purchased: O4 Feb 2026", "2026-02-04"},
                {"Date 2026-02-04", "2026-02-04"},
                {"Delivered 6 Feb 2026|Order date: 04/02/2026", "2026-02-04"},
                {"Ordered 24 Dec", "2025-12-24"},
                {"Order date Wed 2 Dec", "2026-12-02"},
                {"Order date Tue 2 Dec", "2025-12-02"},
                {"Ordered Thursday, 29 Feb", "2024-02-29"},
                {"Delivered on Fri 6 Feb", ""},
                {"Return by 7 Mar 2026", ""},
                {"12 Market Street|5 Mayfair Road", ""},
                {"Delivered 6 Feb 2026", "2026-02-06"},
                {"Refunds within 28 days of purchase only|07/06/25 10:12", "2025-06-07"},
                {"Purchased: 31 Feb 2026", ""}})
            eq(d[1], BillDate.find(List.of(d[0].split("\\|")), LocalDate.parse("2026-12-05")), "bought: " + d[0]);

        eq("card", Bill.parse(List.of(new Screenshot.Line(10, 5, "TOTAL"), new Screenshot.Line(10, 300, "5.00"),
                new Screenshot.Line(50, 5, "Visa Debit"))).get("tender"), "paid by card");
        eq("gift", Bill.parse(List.of(new Screenshot.Line(10, 5, "TOTAL"), new Screenshot.Line(10, 300, "5.00"),
                new Screenshot.Line(50, 5, "Gift Card"), new Screenshot.Line(50, 300, "5.00"))).get("tender"),
                "paid by gift card");

        Store auto = older(dir.resolve("auto.db"));
        auto.add("HSBC debit", Csv.parse("07/06/2025,LIDL GB,-6.00\n30/06/2025,MADEUP,-1.00\n", false));
        auto.add("HSBC Rewards credit card", Csv.parse("01/06/2025,PERKS AT WORK,-25.00\n", false));
        java.util.function.BiFunction<String, String, Map<String, Object>> made3 = (shop, tender) -> Store.map(
                "shop", shop, "date", "2025-06-07", "total", 600L, "tender", tender, "items",
                List.of(Store.map("name", "Milk", "quantity", 1, "pence", 150L),
                        Store.map("name", "Bread", "quantity", 1, "pence", 450L)));
        eq("saved", auto.saveBill(made3.apply("Lidl", "card")).get("status"), "matched to bank payment");
        eq("already", auto.saveBill(made3.apply("Lidl", "card")).get("status"), "same bill not saved twice");
        Map<String, Object> wrongSum = made3.apply("Lidl", "card");
        wrongSum.put("total", 700L);
        // No bank payment of that amount yet: counted now as a payment awaiting its statement.
        long beforeWaiting = (Long) auto.summary("2025-06").get("total");
        Map<String, Object> waitingBill = auto.saveBill(wrongSum);
        eq("saved", waitingBill.get("status"), "a bill without its payment is still added");
        eq(true, ((String) waitingBill.get("note")).contains("Awaiting statement"), "and says it awaits the statement");
        eq("saved", auto.saveBill(made3.apply("Tesco", "card")).get("status"), "no payment at that shop: added too");
        eq(beforeWaiting + 1300, auto.summary("2025-06").get("total"), "both counted as spending now");
        eq(0, ((List<?>) auto.summary("2025-06").get("unmatchedBills")).size(), "nothing left waiting to check");

        String perksId = (String) ((Map<?, ?>) ((List<?>) auto.summary("2025-06").get("giftCards")).get(0)).get("id");
        auto.setGiftCard(perksId, 2500, "Iceland gift card");
        auto.useGiftCard(perksId, "2025-06-01", "Iceland", 2500, "Groceries"); // marked as fully used
        long before3 = (Long) auto.summary("2025-06").get("total");
        eq("saved", auto.saveBill(made3.apply("Iceland", "gift")).get("status"), "taken from a used card");
        Map<String, Object> after3 = auto.summary("2025-06");
        eq(before3, after3.get("total"), "spending unchanged by the split");
        eq(2, ((List<?>) ((Map<?, ?>) ((List<?>) after3.get("giftCards")).get(0)).get("uses")).size(), "entry split");
        eq(true, Json.write(after3.get("groceries")).contains("Bread"), "items on the gift card purchase");

        // Paid by gift card with no card for that shop: a payment straight away, linked to a card later.
        auto.add("HSBC debit", Csv.parse("05/06/2025,VOUCHERSTORE,-8.00\n", false)); // £10 card bought at 20% off
        long beforeGift = (Long) auto.summary("2025-06").get("total");
        Map<String, Object> giftBill = auto.saveBill(made3.apply("Morrisons", "gift"));
        eq("saved", giftBill.get("status"), "a gift card bill is added, not left to check");
        eq(true, ((String) giftBill.get("note")).contains(Store.GIFT_ACCOUNT), "and says it was paid by gift card");
        eq(beforeGift + 600, auto.summary("2025-06").get("total"), "counted at its full value until linked");
        List<?> unlinked = (List<?>) auto.summary("2025-06").get("giftUnlinked");
        eq(1, unlinked.size(), "waiting to be linked to a card");
        eq(1L, auto.allLines().stream().filter(l -> Store.GIFT_ACCOUNT.equals(l.get("account"))
                && "Morrisons".equals(l.get("description"))).count(), "in the transactions as a gift card payment");
        String giftPayment = (String) ((Map<?, ?>) unlinked.get(0)).get("id");
        Map<?, ?> voucherCard = ((List<?>) auto.summary("2025-06").get("giftCards")).stream().map(c -> (Map<?, ?>) c)
                .filter(c -> c.get("date").equals("2025-06-05")).findFirst().orElseThrow();
        eq("already", auto.saveBill(made3.apply("Morrisons", "gift")).get("status"), "the same bill again is already saved");
        eq(1, ((List<?>) auto.summary("2025-06").get("giftUnlinked")).size(), "still one payment");
        long linkedFrom = (Long) auto.summary("2025-06").get("total");
        auto.linkGiftPayment(giftPayment, (String) voucherCard.get("id"));
        eq(beforeGift + 600, auto.summary("2025-06").get("total"), "linked: still at its full value");
        eq(linkedFrom, auto.summary("2025-06").get("total"), "linking changes no total");
        eq(0, ((List<?>) auto.summary("2025-06").get("giftUnlinked")).size(), "nothing left to link");
        Map<?, ?> linkedCard = ((List<?>) auto.summary("2025-06").get("giftCards")).stream().map(c -> (Map<?, ?>) c)
                .filter(c -> c.get("id").equals(voucherCard.get("id"))).findFirst().orElseThrow();
        eq(400L, linkedCard.get("left"), "taken off the card's balance");
        eq(true, Json.write(auto.summary("2025-06").get("groceries")).contains("Bread"), "the bill's items stay with it");
        String linkedTwice = "";
        try {
            auto.linkGiftPayment(giftPayment, (String) voucherCard.get("id"));
        } catch (IllegalArgumentException e) {
            linkedTwice = e.getMessage();
        }
        eq(false, linkedTwice.isEmpty(), "not linked twice");
        auto.undoGiftUse(giftPayment);
        eq(1, ((List<?>) auto.summary("2025-06").get("giftUnlinked")).size(), "undo: waiting to be linked again");
        eq(beforeGift + 600, auto.summary("2025-06").get("total"), "undo: back at its full value, not removed");

        // The same changes sent from the phone at a sync, in order; one that cannot be made is reported.
        String morrisonsCard = (String) voucherCard.get("id");
        List<String> giftFailed = auto.applyGiftActions(List.of(
                Store.map("kind", "rename", "card", morrisonsCard, "label", "Morrisons card"),
                Store.map("kind", "link", "card", morrisonsCard, "payment", giftPayment),
                Store.map("kind", "link", "card", morrisonsCard, "payment", "not-a-payment"),
                Store.map("kind", "fly")));
        eq(2, giftFailed.size(), "an unknown payment and an unknown change are reported");
        Map<?, ?> renamedCard = ((List<?>) auto.summary("2025-06").get("giftCards")).stream().map(c -> (Map<?, ?>) c)
                .filter(c -> c.get("id").equals(morrisonsCard)).findFirst().orElseThrow();
        eq("Morrisons card", renamedCard.get("label"), "renamed from the phone");
        eq(1000L, renamedCard.get("face"), "renaming keeps its value");
        eq(true, ((Map<?, ?>) ((List<?>) renamedCard.get("uses")).get(0)).get("unlink"), "a bill's payment can be unlinked");
        eq(beforeGift + 600, auto.summary("2025-06").get("total"), "linked from the phone");
        eq(-600L, auto.linesForPhone().stream().filter(l -> l.get("id").equals(giftPayment)).findFirst().orElseThrow()
                .get("pence"), "the phone is sent its full value");
        eq(0, auto.applyGiftActions(List.of(Store.map("kind", "unlink", "payment", giftPayment))).size(), "unlinked from the phone");
        eq(1, ((List<?>) auto.summary("2025-06").get("giftUnlinked")).size(), "waiting for a card again");
        friendsAndGiftCards(dir);

        Store kept2 = new Store(dir.resolve("kept.db"));
        java.util.function.BiFunction<String, String, Map<String, Object>> made4 = (shop, day) -> Store.map(
                "shop", shop, "date", day, "total", 250L, "tender", "card", "items",
                List.of(Store.map("name", "Whole Milk 0080001", "quantity", 2, "pence", 250L)));
        eq("saved", kept2.saveBill(made4.apply("Lidl", "2025-06-02")).get("status"), "no payment yet: added as awaiting");
        kept2.saveBill(made4.apply("Lidl", "2025-06-02"));
        kept2.saveBill(made4.apply("Tesco", "2025-06-04"));
        kept2.saveBill(made4.apply("Lidl", "2025-07-10"));
        eq(0, ((List<?>) kept2.summary("").get("unmatchedBills")).size(), "no bills left to check");
        java.util.function.Supplier<Long> awaiting = () -> kept2.allLines().stream()
                .filter(l -> Store.AWAITING.equals(l.get("account"))).count();
        eq(3L, awaiting.get(), "each bill a payment once, awaiting its statement");
        eq(500L, kept2.summary("2025-06").get("total"), "June spending counts the waiting bills");
        java.time.LocalDate monday = java.time.LocalDate.of(2025, 6, 2);
        Map<String, Object> week = kept2.bought(monday, monday.plusDays(6), Set.of(), "");
        eq(500L, week.get("pence"), "week across shops");
        eq(2, week.get("bills") instanceof Integer n ? n : -1, "bills in the week");
        eq(250L, kept2.bought(monday, monday.plusDays(6), Set.of("Tesco"), "").get("pence"), "one shop");
        Map<String, Object> year = kept2.product("Whole Milk", 2025);
        eq(750L, ((Map<?, ?>) year.get("total")).get("pence"), "annual total");
        eq(6L, ((Map<?, ?>) year.get("total")).get("quantity"), "annual quantity");
        eq(500L, ((Map<?, ?>) ((List<?>) year.get("months")).get(5)).get("pence"), "June");
        kept2.add("HSBC debit", Csv.parse("02/06/2025,LIDL GB,-2.50\n", false));
        eq(2L, awaiting.get(), "matched when the statement arrived");
        eq(500L, kept2.summary("2025-06").get("total"), "the bank's payment replaced the waiting one, not added to it");
        eq(true, kept2.allLines().stream().anyMatch(l -> "HSBC debit".equals(l.get("account")) && "Groceries".equals(l.get("category"))),
                "bank payment categorised");
        kept2.add("HSBC debit", Csv.parse("02/06/2025,LIDL GB,-2.50\n", false));
        eq(2L, awaiting.get(), "importing the statement again changes nothing");
        Map<String, Object> cashBill = made4.apply("Lidl", "2025-07-15");
        cashBill.put("tender", "cash");
        eq(true, ((String) kept2.saveBill(cashBill).get("note")).contains("as cash"), "a cash bill is a cash payment");
        eq(2L, awaiting.get(), "and does not wait for a statement");
        // A waiting payment sent from the phone is matched here too, so the laptop does not count it twice.
        kept2.syncWithPhone(List.of(Store.map("id", "abcdefabcdefabcdefabcdef", "date", "2025-08-01", "account", Store.AWAITING,
                "description", "Aldi", "pence", -400L, "category", "Groceries", "manual", false, "source", "manual")),
                Map.of(), Map.of(), List.of());
        eq(3L, awaiting.get(), "phone bill counted while waiting");
        kept2.add("HSBC debit", Csv.parse("02/08/2025,ALDI STORES MADEUP,-4.00\n", false));
        eq(2L, awaiting.get(), "and swapped for the bank payment");
        eq(400L, kept2.summary("2025-08").get("total"), "counted once");
        eq(1000L, ((Map<?, ?>) kept2.product("Whole Milk", 2025).get("total")).get("pence"), "still counted once (plus the cash bill)");
        kept2.renameProduct("Whole Milk", "Milk");
        eq(1000L, ((Map<?, ?>) kept2.product("Milk", 2025).get("total")).get("pence"), "renamed");

        eq("West Country Whole Milk 4 Pint", Purchases.tidy("W.Coun WholeMi1k 4PT"), "short forms and misreading");
        eq("McVitie's Digestives", Purchases.tidy("McVitie's Digestives"), "brand names left alone");
        eq("Bananas", Purchases.tidy("Bananas 0080008"), "codes dropped");
        Store names = new Store(dir.resolve("names.db"));
        names.addItems(Receipts.simple("date,store,item,quantity,total\n02/06/2025,Lidl,WholeMi1k,1,1.00\n"
                + "03/06/2025,Tesco,Whole Milk,1,1.10\n03/06/2025,Tesco,Avocados,1,1.00\n"
                + "04/06/2025,Lidl,Avocado,1,0.90\n"));
        java.time.LocalDate start6 = java.time.LocalDate.of(2025, 6, 1);
        Map<String, Object> grouped = names.bought(start6, start6.plusDays(29), Set.of(), "");
        eq(3, ((List<?>) grouped.get("items")).size(), "mended names counted together");
        eq(1, ((List<?>) grouped.get("alike")).size(), "near duplicate suggested, not merged");

        var asked = new StringBuilder();
        ProductLookup.fetcher = uri -> {
            asked.append(uri);
            return "{\"hits\":[{\"product_name\":\"Whole Milk\",\"brands\":[\"xx:Abroad\"],\"quantity\":\"1 l\"},"
                    + "{\"product_name\":\"British Whole Milk\",\"brands\":\"Madeup Farm\","
                    + "\"countries_tags\":[\"en:united-kingdom\"],\"_score\":10.4},{\"product_name\":\"\"}]}";
        };
        eq(List.of("Madeup Farm British Whole Milk", "Abroad Whole Milk 1 l"),
                ProductLookup.search("Whole Milk: \"4\" AND 4111111111"), "suggestions, UK first");
        eq(true, asked.toString().startsWith("https://search.openfoodfacts.org/search?")
                && !asked.toString().contains("4111") && !asked.toString().contains("AND"), "only the plain name sent");
        Store learnt = new Store(dir.resolve("learnt.db"));
        learnt.addItems(Receipts.simple("date,store,item,quantity,total\n02/06/2025,Lidl,Frz Brry Mdly,1,2.99\n"));
        learnt.renameProduct("Frz Brry Mdly", "Four Berry Medley");
        learnt.addItems(Receipts.simple("date,store,item,quantity,total\n09/06/2025,Lidl,FRZ BRRY MDLY,2,5.98\n"));
        eq(3L, ((Map<?, ?>) learnt.product("Four Berry Medley", 2025).get("total")).get("quantity"),
                "the same word maps by itself next time");

        Store quiet = new Store(dir.resolve("quiet.db"));
        quiet.addItems(Receipts.simple("date,store,item,quantity,total\n02/06/2025,Lidl,Zorvik Quandle Mebb,1,2.99\n"
                + "02/06/2025,Tesco,Blorp Krunk,1,1.00\n02/06/2025,Tesco,Whole Milk,1,1.00\n"
                + "02/06/2025,Lidl,Bananas Loose,1,1.00\n02/06/2025,Amazon,Private Thing,1,9.00\n"));
        var sentTo = new ArrayList<String>();
        ProductLookup.fetcher = uri -> {
            sentTo.add(uri.getQuery());
            return "{\"hits\":[{\"product_name\":\"Frozen Zorvik Quandle Mebb 500g\"},{\"product_name\":\"Blorp Krunk A\"},"
                    + "{\"product_name\":\"Blorp Krunk B\"}]}";
        };
        eq(true, App.checkOneProduct(quiet), "first unfamiliar product");
        eq(true, App.checkOneProduct(quiet), "second unfamiliar product");
        eq(false, App.checkOneProduct(quiet), "familiar names and Amazon never sent");
        eq(false, sentTo.toString().matches("(?s).*(Private|Milk|Banana).*"), "only unfamiliar names went");
        Map<String, Object> quietly = quiet.summary("2025-06");
        eq(1, ((List<?>) quietly.get("autoNamed")).size(), "clear match applied");
        eq("Blorp Krunk", ((Map<?, ?>) ((List<?>) quietly.get("toConfirm")).get(0)).get("name"), "unclear one asked");
        quiet.renameProduct("Blorp Krunk", "Blorp Krunk");
        eq(0, ((List<?>) quiet.summary("2025-06").get("toConfirm")).size(), "kept as it is, not asked again");
        quiet.addItems(Receipts.simple("date,store,item,quantity,total\n09/06/2025,Tesco,Krunk Large,1,1.00\n"));
        eq(false, App.checkOneProduct(quiet), "a word you have confirmed is now familiar");
        quiet.undoAutoName("Zorvik Quandle Mebb");
        eq(false, App.checkOneProduct(quiet), "not looked up again");

        // Copied from a web page: tabs, wide spaces and a price on its own line.
        Map<String, Object> pasted = Bill.fromText("""
                Lidl
                Plums 0080111\t0.99 A
                Fruit Reward          -0.99
                Frozen Prawns 2 x £2.89   5.78 A
                Whole Milk
                1.55 A

                Melon 0080222 5.72 A
                  5.252 kg @ £1.09/kg
                TOTAL   13.05
                CARD   13.05
                Date: 07/06/25   Time: 08:57:16
                Visa Debit
                """);
        eq("2025-06-07", pasted.get("date"), "pasted date");
        eq(1305L, pasted.get("total"), "pasted total");
        eq("card", pasted.get("tender"), "pasted tender");
        eq(List.of("Plums 1 0", "Frozen Prawns 2 578", "Whole Milk 1 155", "Melon 1 572"),
                ((List<?>) pasted.get("items")).stream().map(i -> ((Map<?, ?>) i).get("name") + " "
                        + ((Map<?, ?>) i).get("quantity") + " " + ((Map<?, ?>) i).get("pence")).toList(),
                "pasted items");

        Store loose = new Store(dir.resolve("loose.db"));
        java.util.function.BiFunction<Long, String, Map<String, Object>> misread = (price, day) -> Store.map(
                "shop", "Lidl", "date", day, "total", 1000L, "tender", "card", "items",
                List.of(Store.map("name", "Milk", "quantity", 1, "pence", price)));
        eq("saved", loose.saveBill(misread.apply(400L, "2025-06-07")).get("status"), "added while it waits for a payment");
        loose.add("HSBC debit", Csv.parse("09/06/2025,LIDL GB MADEUP,-10.00\n20/06/2025,LIDL GB MADEUP,-10.00\n", false));
        eq(0, ((List<?>) loose.summary("").get("unmatchedBills")).size(), "linked by total though lines are short");
        eq("already", loose.saveBill(misread.apply(400L, "2025-06-07")).get("status"), "second copy not counted");
        eq("saved", loose.saveBill(misread.apply(1000L, "2025-06-07")).get("status"), "complete reading replaces it");
        eq("already", loose.saveBill(misread.apply(900L, "2025-06-07")).get("status"), "a poorer one does not");
        java.time.LocalDate june7 = java.time.LocalDate.of(2025, 6, 7);
        eq(1000L, loose.bought(june7, june7.plusDays(2), Set.of(), "").get("pence"), "counted once, with the better lines");
        Map<String, Object> over = loose.saveBill(misread.apply(1500L, "2025-06-20"));
        eq("saved", over.get("status"), "linked though lines are over");
        eq(true, ((String) over.get("note")).contains("Check the items"), "flagged to check");

        Map<String, Object> phone = Bill.fromText("""
                22:59 Vo 4G vo R4G 1.38
                K/S 70 1.38
                Salmon Fillet E3.49 6.98 A
                15% off coupon -1.04
                TOTAL 5.94
                """);
        eq(1, ((List<?>) phone.get("items")).size(), "status bar ignored: " + phone.get("items"));
        Map<?, ?> salmon = (Map<?, ?>) ((List<?>) phone.get("items")).get(0);
        eq("Salmon Fillet", salmon.get("name"), "unit price taken off the name");
        eq(2, salmon.get("quantity"), "quantity worked out");
        eq(594L, salmon.get("pence"), "coupon applied");
        Map<String, Object> merged3 = Bill.fromText("""
                Oranges 008013 x El .39 4.17 A
                Easy Peelers3 x 2.97 A
                Gyozas 2 X El .99 3.98 A
                TOTAL 11.12
                """);
        eq(List.of("Oranges 3", "Easy Peelers 3", "Gyozas 2"), ((List<?>) merged3.get("items")).stream()
                .map(i -> ((Map<?, ?>) i).get("name") + " " + ((Map<?, ?>) i).get("quantity")).toList(),
                "quantities and names mended");
        // Two readings that each lose half of a different price.
        var one1 = List.of(new Screenshot.Line(100, 40, "Sugar"), new Screenshot.Line(100, 600, "2."),
                new Screenshot.Line(130, 40, "Sauce"), new Screenshot.Line(130, 600, "o."),
                new Screenshot.Line(130, 630, "59 A"), new Screenshot.Line(160, 40, "TOTAL"),
                new Screenshot.Line(160, 600, "2.74"));
        var one2 = List.of(new Screenshot.Line(101, 600, "2."), new Screenshot.Line(101, 630, "15 A"));
        Map<String, Object> joined = Bill.parse(Bill.stitch(List.of(one1, one2), 720));
        eq(274L, ((List<?>) joined.get("items")).stream().mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum(),
                "prices taken from either reading");

        Map<String, Object> discounted = Bill.fromText("""
                Lidl
                Pizza 1.29 A
                Free Bakery Prize -1.29
                Loaf 1.09 A
                TOTAL 1.09
                Date: 24/02/26
                TOTAL DISCOUNT 1.29
                """);
        eq(109L, discounted.get("total"), "total discount is not the total");

        // Iceland: an AMOUNT and a SAVING column, a QTY column, a multi-buy saving after the total, then the balance due.
        String iceland = """
                Iceland
                QTY DESCRIPTION AMOUNT SAVING
                1 LARGE EGGS 6 PACK £1.80 £0.00
                2 SHORTBRD FINGER 300G £2.00 £0.00
                1 CHILLI CRUNCH 450G £4.00 -£0.67
                1 CHICKEN TENDERS 450G £4.00 -£0.67
                1 SHREDDED CHICKEN £4.00 -£0.66
                Sold Items: 6
                Total £15.80
                SAVINGS:
                Mix & Match 3 For £10.00 - Core -£2.00
                BALANCE DUE £13.80
                TENDERS:
                Gift Card £13.80
                Your Total Savings Today is -£2.00
                03/12/2026 18:57
                """;
        Map<String, Object> ice = Bill.fromText(iceland);
        eq(1380L, ice.get("total"), "Iceland: the balance due is what was paid");
        eq("gift", ice.get("tender"), "Iceland: paid by gift card");
        eq("[LARGE EGGS 6 PACK 1 180 0, SHORTBRD FINGER 300G 2 200 0, CHILLI CRUNCH 450G 1 333 67, "
                + "CHICKEN TENDERS 450G 1 333 67, SHREDDED CHICKEN 1 334 66]",
                ((List<?>) ice.get("items")).stream().map(o -> (Map<?, ?>) o)
                        .map(i -> i.get("name") + " " + i.get("quantity") + " " + i.get("pence") + " " + i.get("saved")).toList().toString(),
                "Iceland: price from AMOUNT, money off from SAVING, count from QTY");
        // The same bill photographed: both price columns are separate pieces, a little lower than their names.
        List<Screenshot.Line> icePieces = new ArrayList<>();
        String[] rowsRead = iceland.strip().split("\n");
        for (int r = 0; r < rowsRead.length; r++) {
            java.util.regex.Matcher two = java.util.regex.Pattern.compile("^(.*?) (-?£\\d+\\.\\d\\d) (-?£\\d+\\.\\d\\d)$").matcher(rowsRead[r]);
            if (two.matches()) {
                icePieces.add(new Screenshot.Line(r * 40, 20, two.group(1)));
                icePieces.add(new Screenshot.Line(r * 40 + 14, 520, two.group(2)));
                icePieces.add(new Screenshot.Line(r * 40 + 15, 640, two.group(3)));
            } else icePieces.add(new Screenshot.Line(r * 40, 20, rowsRead[r]));
        }
        Map<String, Object> icePhoto = Bill.parse(Bill.level(icePieces));
        eq(ice.get("items"), icePhoto.get("items"), "Iceland photo: both price columns stay with their item");
        eq(1380L, icePhoto.get("total"), "Iceland photo: balance due");
        // A faint, tilted one: the headings, the shop and "BALANCE DUE" are misread, and at different heights.
        List<Screenshot.Line> faint = List.of(new Screenshot.Line(44, 424, "lceland"),
                new Screenshot.Line(553, 591, "Store Hanager : Sam"),
                new Screenshot.Line(589, 1122, "SAVING"),
                new Screenshot.Line(594, 961, "AMOUNI"),
                new Screenshot.Line(599, 403, "QIY DESCRIPION"),
                new Screenshot.Line(680, 1119, "£0.00"),
                new Screenshot.Line(684, 400, "1 BROWN BREAD 800G"),
                new Screenshot.Line(684, 944, "£1.50"),
                new Screenshot.Line(729, 1118, "£0.00"),
                new Screenshot.Line(730, 403, "I ORANGE JUICE 1L"),
                new Screenshot.Line(731, 944, "£2.50"),
                new Screenshot.Line(772, 403, "2 FISH FINGERS 10PK"),
                new Screenshot.Line(778, 945, "£6.00"),
                new Screenshot.Line(779, 1117, "-£1.00"),
                new Screenshot.Line(815, 403, "1 GARDEN PEAS 900G"),
                new Screenshot.Line(827, 944, "£2.00"),
                new Screenshot.Line(827, 1115, "£0.00"),
                new Screenshot.Line(945, 466, "Sold IteMlS:"),
                new Screenshot.Line(963, 1177, "5"),
                new Screenshot.Line(1026, 463, "BALANCE DE"),
                new Screenshot.Line(1045, 1092, "£11.00"),
                new Screenshot.Line(1146, 431, "TENDEKS:"),
                new Screenshot.Line(1435, 454, "Credit/Debit Car ds"),
                new Screenshot.Line(1472, 1089, "£11.00"),
                new Screenshot.Line(1526, 480, "MastorCard"),
                new Screenshot.Line(1696, 474, "ANOUHT:"),
                new Screenshot.Line(1702, 681, "11. 00"),
                new Screenshot.Line(1732, 475, "TOTAL:"),
                new Screenshot.Line(1739, 679, "£11.00"));
        Map<String, Object> dim = Bill.parse(Bill.level(faint));
        eq("Iceland 1100", dim.get("shop") + " " + dim.get("total"), "faint Iceland photo: shop and total");
        eq("[BROWN BREAD 800G 1 150 0, ORANGE JUICE 1L 1 250 0, FISH FINGERS 10PK 2 500 100, GARDEN PEAS 900G 1 200 0]",
                ((List<?>) dim.get("items")).stream().map(o -> (Map<?, ?>) o)
                        .map(i -> i.get("name") + " " + i.get("quantity") + " " + i.get("pence") + " " + i.get("saved")).toList().toString(),
                "faint Iceland photo: the saving is never taken for the price");
        Map<String, Object> dimmer = Bill.parse(Bill.level(faint.stream().filter(l -> !l.text().equals("£2.50")).toList()));
        eq(true, dimmer.get("items").toString().contains("name=ORANGE JUICE 1L, quantity=1, pence=250"),
                "a price not read is what is left of the total, not the 0.00 beside it");
        Map<String, Object> gratis = Bill.fromText("""
                Lidl
                Doughnut 0.49 A
                Free Bakery Prize -0.49
                TOTAL 0.00
                27/02/26
                You saved 0.49
                """);
        Store freebie = new Store(dir.resolve("free.db"));
        eq("saved", freebie.saveBill(gratis).get("status"), "free bill needs no payment");
        freebie.saveBill(Bill.fromText("Lidl\nDoughnut 0.49 A\nFree Bakery Prize -0.49\nTOTAL 0.00\n27/02/26\n"));
        eq(0, ((List<?>) freebie.summary("").get("unmatchedBills")).size(), "not left waiting");
        java.time.LocalDate feb = java.time.LocalDate.of(2026, 2, 27);
        eq(1, ((List<?>) freebie.bought(feb, feb, Set.of(), "").get("items")).size(), "free item recorded once");
        eq(1, freebie.bought(feb, feb, Set.of(), "").get("bills"), "one bill");

        var gave = freebie.bought(feb, feb, Set.of(), "");
        eq(49L, gave.get("saved"), "discount on a free bill kept");
        eq(0L, gave.get("pence"), "nothing paid");
        eq(129L, ((Map<?, ?>) ((List<?>) discounted.get("items")).get(0)).get("saved"), "money off noted on its item");

        // A bill saved without discounts gains them when read again.
        Store reread = new Store(dir.resolve("reread.db"));
        reread.saveBill(Bill.fromText("Lidl\nDoughnut 0.00 A\nTOTAL 0.00\n27/02/26\n"));
        reread.saveBill(gratis);
        eq(49L, reread.bought(feb, feb, Set.of(), "").get("saved"), "free bill read again");

        Map<String, Object> ell = Bill.fromText("""
                Lidl
                Oranges 00804 x El .89 7.56 A
                Grapes 0080485 l. 89 A
                Price Cut -0.50
                TOTAL 8.95
                23/02/26
                """);
        Map<?, ?> fruit = (Map<?, ?>) ((List<?>) ell.get("items")).get(0), grapes = (Map<?, ?>) ((List<?>) ell.get("items")).get(1);
        eq("Oranges", fruit.get("name"), "unit price read with a small L is not part of the name");
        eq(4, fruit.get("quantity"), "quantity from that unit price");
        eq(139L, grapes.get("pence"), "price read with a small L");
        eq(50L, grapes.get("saved"), "its discount stays with it");

        Store billed = new Store(dir.resolve("billed.db"));
        billed.add("Monzo", Csv.parse("10/11/2026,TESCO STORES,-6.05\n11/11/2026,OTHER SHOP,-40.00\n", false));
        List<Map<String, Object>> offered = billed.paymentsFor("2026-11-10", 605);
        eq("TESCO STORES", offered.get(0).get("description"), "closest amount offered first");
        billed.setItems((String) offered.get(0).get("id"),
                List.of(new Receipts.Line(any, "", "Whole Milk", 1, 165, "")), false);
        eq(true, billed.paymentsFor("2026-11-10", 605).get(0).get("has_items"), "marked as having items");

        // A stand-in for the local model server.
        var fake = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var seen = new StringBuilder();
        fake.createContext("/v1/chat/completions", x -> {
            seen.append(x.getRequestHeaders().getFirst("Authorization")).append(' ')
                    .append(new String(x.getRequestBody().readAllBytes()));
            byte[] reply = "{\"choices\":[{\"message\":{\"content\":\"{\\\"categories\\\":[]}\"}}]}".getBytes();
            x.sendResponseHeaders(200, reply.length);
            x.getResponseBody().write(reply);
            x.close();
        });
        fake.start();
        Files.writeString(dir.resolve("key.txt"), "﻿made-up-key\r\n");
        System.setProperty("llm.keyfile", dir.resolve("key.txt").toString());
        System.setProperty("llm.url", "http://127.0.0.1:" + fake.getAddress().getPort());
        eq("{\"categories\":[]}", Assistant.run("hello"), "local model reply");
        eq(true, seen.toString().startsWith("Bearer made-up-key ") && seen.toString().contains("\"enable_thinking\":false"),
                "key and settings sent");
        fake.stop(0);
        System.setProperty("llm.url", "http://example.com");
        message = "";
        try {
            Assistant.run("hello");
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("The model address must be on this laptop.", message, "remote address refused");

        var server = App.start(reloaded, 0);
        try {
            String base = "http://localhost:" + server.getAddress().getPort();
            HttpClient http = HttpClient.newHttpClient();
            eq(200, status(http, HttpRequest.newBuilder(URI.create(base + "/api/summary"))), "summary");
            eq(200, status(http, HttpRequest.newBuilder(URI.create(base + "/")).HEAD()), "HEAD answered without error");
            eq(403, status(http, HttpRequest.newBuilder(URI.create(base + "/api/budget"))
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))), "post without header");
            eq(400, status(http, HttpRequest.newBuilder(URI.create(base + "/api/budget")).header("X-Spend", "1")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"category\":\"Nope\",\"pence\":1}"))), "bad category");
            eq(400, status(http, HttpRequest.newBuilder(URI.create(base + "/api/summary?month=x"))), "bad month");
            eq("{\"error\":\"Enter a valid date, such as 2026-11-30.\"}", http.send(HttpRequest.newBuilder(
                    URI.create(base + "/api/summary?month=x")).build(), HttpResponse.BodyHandlers.ofString()).body(),
                    "bad date explained plainly");
            eq("{\"error\":\"Enter a valid number.\"}", http.send(HttpRequest.newBuilder(
                    URI.create(base + "/api/bill/payments?date=2026-11-01&total=abc")).build(),
                    HttpResponse.BodyHandlers.ofString()).body(), "bad number explained plainly");
            eq(200, status(http, HttpRequest.newBuilder(URI.create(base + "/api/ask")).header("X-Spend", "1")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"question\":\"groceries?\"}"))), "ask");
            eq(400, status(http, HttpRequest.newBuilder(URI.create(base + "/api/budget")).header("X-Spend", "1")
                    .POST(HttpRequest.BodyPublishers.ofString("[".repeat(100_000)))), "deeply nested JSON");
            eq(400, status(http, HttpRequest.newBuilder(URI.create(base + "/api/import?account=Monzo"))
                    .header("X-Spend", "1")
                    .POST(HttpRequest.BodyPublishers.ofString("01/11/2026,X,1e999999999\n"))), "huge exponent");

            var calls = new ArrayList<java.util.concurrent.CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 40; i++)
                calls.add(http.sendAsync(HttpRequest.newBuilder(URI.create(base + "/api/import?account=Monzo"))
                        .header("X-Spend", "1")
                        .POST(HttpRequest.BodyPublishers.ofString("15/07/2026,Parallel,-1.00\n")).build(),
                        HttpResponse.BodyHandlers.ofString()));
            for (var c : calls) eq(200, c.join().statusCode(), "parallel import");
            eq(100L, reloaded.summary("2026-07").get("total"), "parallel imports add one row");
        } finally {
            server.stop(0);
        }

        // Savings stop at the last day every account in use is imported to.
        Store saved = new Store(dir.resolve("savings.db"));
        saved.add("HSBC debit", Csv.parse("""
                01/11/2026,MADEUP EMPLOYER,2000.00
                01/12/2026,MADEUP EMPLOYER,2000.00
                """, false));
        saved.add("HSBC Rewards credit card", Csv.parse("""
                05/11/2026,TESCO STORES,-300.00
                26/11/2026,MADEUP SHOP,-100.00
                """, false));
        saved.add("Monzo", Csv.parse("01/03/2026,MADEUP CAFE,-5.00\n", false)); // not used for months
        Map<String, Object> left = saved.savings(LocalDate.parse("2026-12-05"));
        eq("2026-11-26", left.get("to"), "savings stop where the card statement ends");
        eq(159500L, left.get("total"), "December salary waits for December spending"); // 2000 - 400 - 5 (old Monzo)
        eq(200000L, left.get("ahead"), "income after the cut-off reported");
        eq(List.of("HSBC Rewards credit card"), left.get("behind"), "the account holding the date back is named");

        // Sync with the phone: same ids for the same statement, hand-set categories, conflicts, deletions.
        {
        Store synced = new Store(dir.resolve("sync.db"));
        synced.add("HSBC debit", Csv.parse("01/11/2026,TESCO STORES,-10.00\n02/11/2026,MADEUP GYM,-20.00\n", false));
        String syncTesco = Store.hash("HSBC debit|2026-11-01|-1000|TESCO STORES|1");
        String syncGym = Store.hash("HSBC debit|2026-11-02|-2000|MADEUP GYM|1");
        synced.setCategory(syncGym, "Fitness", null);
        String syncTyped = Store.hash("typed on the phone");
        Map<?, ?> fromPhone = (Map<?, ?>) Json.parse("""
                {"transactions":[
                  {"id":"%s","date":"2026-11-03","account":"Cash","description":"Corner cafe","pence":-500,"category":"Eating out","manual":true,"source":"manual"},
                  {"id":"%s","date":"2026-11-01","account":"HSBC debit","description":"TESCO STORES","pence":-1000,"category":"Work lunches","manual":true},
                  {"id":"%s","date":"2026-11-02","account":"HSBC debit","description":"MADEUP GYM","pence":-2000,"category":"Health","manual":true}],
                 "rules":{"pret a":"Work lunches"},"budgets":{"Groceries":15000},"deleted":[]}
                """.formatted(syncTyped, syncTesco, syncGym));
        Map<String, Object> syncBack = synced.syncWithPhone((List<?>) fromPhone.get("transactions"), (Map<?, ?>) fromPhone.get("rules"),
                (Map<?, ?>) fromPhone.get("budgets"), List.of());
        eq(1, syncBack.get("added"), "payment typed on the phone added");
        eq(1, syncBack.get("recategorised"), "category set on the phone taken");
        eq(1, syncBack.get("conflicts"), "set by hand on both: laptop kept");
        Map<String, Map<String, Object>> syncById = new HashMap<>();
        for (Object o : (List<?>) syncBack.get("transactions")) syncById.put((String) ((Map<?, ?>) o).get("id"), (Map<String, Object>) o);
        eq("Work lunches", syncById.get(syncTesco).get("category"), "phone's category returned");
        eq(true, syncById.get(syncTesco).get("manual"), "and marked as set by hand");
        eq("Fitness", syncById.get(syncGym).get("category"), "laptop's category kept on conflict");
        eq(3, syncById.size(), "no duplicates");
        eq(true, syncBack.get("rules").toString().contains("pret a"), "phone rule added");
        eq(true, syncBack.get("budgets").toString().contains("15000"), "phone budget added");
        // A rule removed on one side stays removed, though the other still has it.
        synced.removeRule("pret a");
        Map<String, Object> ruleBack = synced.syncWithPhone(List.of(), Map.of("pret a", "Work lunches"), Map.of(), List.of());
        eq("[] [pret a]", ruleBack.get("rules") + " " + ruleBack.get("rulesRemoved"), "the phone's copy does not bring it back");
        synced.mergeRuleChanges(List.of(Map.of("keyword", "pret a", "removed", false)));
        ruleBack = synced.syncWithPhone(List.of(), Map.of("pret a", "Health"), Map.of(), List.of());
        eq("Health []", ((Map<?, ?>) ((List<?>) ruleBack.get("rules")).get(0)).get("category") + " " + ruleBack.get("rulesRemoved"), "made again on the phone");
        synced.mergeRuleChanges(List.of(Map.of("keyword", "pret a", "removed", true)));
        eq(List.of(), synced.rulesForPhone(), "removed on the phone");
        Map<String, Object> syncAgain = synced.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(syncTyped, syncTesco));
        eq(1, syncAgain.get("removed"), "deleted on the phone: only the typed-in payment goes");
        eq(2, ((List<?>) syncAgain.get("transactions")).size(), "statement payment stays");
        message = "";
        try {
            synced.syncWithPhone(List.of(Map.of("id", "x")), Map.of(), Map.of(), List.of());
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        eq("A payment from the phone could not be read.", message, "bad sync data refused");

        // Items read from a bill on the phone go to the laptop; a payment with items there keeps them.
        Map<?, ?> phoneBills = (Map<?, ?>) Json.parse("""
                [{"transaction_id":"%s","name":"Bread","quantity":1,"pence":120,"saved":0},
                 {"transaction_id":"%s","name":"Milk","quantity":2,"pence":180,"saved":20},
                 {"transaction_id":"%s","name":"Protein bar","quantity":1,"pence":2000}]
                """.formatted(syncGym, syncGym, "f".repeat(24)) .replace("[", "{\"x\":[").replace("]", "]}"));
        Map<String, Object> syncItems = synced.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), (List<?>) phoneBills.get("x"));
        eq(1, syncItems.get("bills"), "one bill attached on the laptop (unknown payment skipped)");
        eq(true, syncItems.get("items").toString().contains("Milk"), "items returned to the phone");
        Map<String, Object> syncItems2 = synced.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(),
                List.of(Map.of("transaction_id", syncGym, "name", "Something else", "quantity", 1L, "pence", 300L)));
        eq(0, syncItems2.get("bills"), "laptop's items kept");
        // Corrected by hand on the phone: the phone's list replaces the laptop's.
        Map<String, Object> syncEdited = synced.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(),
                List.of(Map.of("transaction_id", syncGym, "name", "Bread", "quantity", 1L, "pence", 150L, "saved", 0L)),
                List.of(), List.of(syncGym, "not-an-id"), Map.of());
        eq(1, syncEdited.get("bills"), "phone's corrected items taken");
        eq(true, syncEdited.get("items").toString().contains("pence=150") && !syncEdited.get("items").toString().contains("Milk"),
                "laptop now has the corrected list only");
        Map<String, Object> syncCleared = synced.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), List.of(),
                List.of(), List.of(syncGym), Map.of());
        eq(false, syncCleared.get("items").toString().contains(syncGym), "items removed on the phone are removed here");

        // Bills has subcategories; one made on the phone goes under its parent here too.
        Map<?, ?> parents = synced.categoryParents();
        eq("Bills", parents.get("Electricity"), "electricity is under bills");
        eq("Bills", parents.get("Wifi & broadband"), "wifi is under bills");
        eq("Food", parents.get("Groceries"), "existing grouping kept");
        Map<String, Object> syncParents = synced.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of("Gym membership", "Bills", "Groceries", "Shopping", "Bad", "Income"));
        Map<?, ?> phoneGrouping = (Map<?, ?>) syncParents.get("categoryParents");
        eq("Bills", phoneGrouping.get("Gym membership"), "a subcategory made on the phone");
        eq("Food", phoneGrouping.get("Groceries"), "the laptop's own grouping stays");
        eq(false, phoneGrouping.containsKey("Bad"), "only spending categories are grouped");
        }

        // Personal agent tools: "total bills from June 2025 to April 2026, without mobile and wifi".
        Store agentStore = new Store(dir.resolve("agent.db"));
        agentStore.add("HSBC debit", Csv.parse("""
                03/05/2025,BRITISH GAS,-70.00
                03/06/2025,BRITISH GAS,-80.00
                06/06/2025,EE MOBILE,-22.00
                10/06/2025,VIRGIN MEDIA BROADBAND,-35.00
                04/07/2025,THAMES WATER,-38.50
                01/04/2026,COUNCIL TAX MADEUP,-150.00
                06/04/2026,EE MOBILE,-22.00
                03/05/2026,BRITISH GAS,-90.00
                20/06/2025,TESCO STORES,-40.00
                01/06/2025,MADEUP EMPLOYER,2000.00
                """, false));
        PersonalAgent agent = new PersonalAgent(agentStore, "t".repeat(40));
        Map<?, ?> init = (Map<?, ?>) ((Map<?, ?>) agent.rpc(Json.parse(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}"))).get("result");
        eq("2025-06-18", init.get("protocolVersion"), "MCP handshake");
        eq(null, agent.rpc(Json.parse("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")), "notification needs no answer");
        List<?> tools = (List<?>) ((Map<?, ?>) ((Map<?, ?>) agent.rpc(Json.parse(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))).get("result")).get("tools");
        eq(16, tools.size(), "eleven read-only tools and five for budgets");
        String toolsJson = Json.write(tools);
        eq(false, toolsJson.contains(":null"), "no empty values in the tool schemas (agents reject every tool for one)");
        eq(16, toolsJson.split("\"country\":\\{\"type\":\"string\"", -1).length - 1, "every tool offers the country");
        java.util.function.Function<String, String> tool = toolArgs -> {
            Map<?, ?> r = (Map<?, ?>) ((Map<?, ?>) agent.rpc(Json.parse(
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":" + toolArgs + "}"))).get("result");
            return (String) ((Map<?, ?>) ((List<?>) r.get("content")).get(0)).get("text");
        };
        String bills = tool.apply("{\"name\":\"spending_total\",\"arguments\":{\"categories\":[\"Bills\"],"
                + "\"from\":\"2025-06-01\",\"to\":\"2026-04-30\",\"exclude_words\":[\"ee mobile\",\"broadband\"]}}");
        eq(true, bills.contains("\"total\":\"£268.50\""), "bills without mobile and wifi"); // 80 + 38.50 + 150
        eq(true, bills.contains("\"payments\":3"), "three bills counted");
        eq(true, bills.contains("imported only to 2026-05-03") == false, "range inside the imported data: no warning");
        String byPayee = tool.apply("{\"name\":\"spending_total\",\"arguments\":{\"categories\":[\"Bills\"],\"group_by\":\"merchant\"}}");
        eq(true, byPayee.contains("groups"), "payees listed to choose exclusions");
        eq(true, tool.apply("{\"name\":\"spending_total\",\"arguments\":{\"categories\":[\"Nonsense\"]}}")
                .startsWith("Error: Unknown category"), "unknown category refused, not guessed");
        eq(true, tool.apply("{\"name\":\"spending_total\",\"arguments\":{\"to\":\"2027-01-01\"}}").contains("incomplete"),
                "range beyond the imports is flagged");
        eq(true, tool.apply("{\"name\":\"month_summary\",\"arguments\":{\"month\":\"2025-06\"}}").contains("\"income\":\"£2,000.00\""),
                "month summary");
        eq(true, tool.apply("{\"name\":\"delete_everything\",\"arguments\":{}}").startsWith("Error: Unknown tool"), "no other tools");

        // The personal agent reads bills: "what chocolate did I buy at Lidl today?" (an invented bill, in a store of its own)
        Store billStore = new Store(dir.resolve("agent-bills.db"));
        LocalDate today = LocalDate.now();
        billStore.addAwaiting(today.toString(), "Lidl", 402, List.of(
                new Receipts.Line(today, "Lidl", "MILK CHOC HAZELNUT 100G", 2, 178, "", 20),
                new Receipts.Line(today, "Lidl", "Dark Chocolate 70%", 1, 129, "", 0),
                new Receipts.Line(today, "Lidl", "Bananas", 1, 95, "", 0)), false);
        billStore.addAwaiting(today.minusDays(3).toString(), "Tesco", 150, List.of(
                new Receipts.Line(today.minusDays(3), "Tesco", "Chocolate buttons", 1, 150, "", 0)), false);
        PersonalAgent billAgent = new PersonalAgent(billStore, "t".repeat(40));
        java.util.function.Function<String, String> billTool = toolArgs -> {
            Map<?, ?> r = (Map<?, ?>) ((Map<?, ?>) billAgent.rpc(Json.parse(
                    "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":" + toolArgs + "}"))).get("result");
            return (String) ((Map<?, ?>) ((List<?>) r.get("content")).get(0)).get("text");
        };
        String choc = billTool.apply("{\"name\":\"list_bill_items\",\"arguments\":{\"from\":\"" + today + "\",\"to\":\"" + today
                + "\",\"shops\":[\"lidl\"],\"items\":[\"chocolate\"]}}");
        eq(true, choc.contains("\"lines_found\":2"), "both chocolates, not the bananas or Tesco's " + choc);
        eq(true, choc.contains("\"as_printed\":\"MILK CHOC HAZELNUT 100G\""), "till short form \"choc\" found, as printed");
        eq(true, choc.contains("\"quantity\":2") && choc.contains("\"paid\":\"£1.78\"") && choc.contains("\"each\":\"£0.89\""),
                "quantity, price paid and price each");
        eq(true, choc.contains("\"money_off\":\"£0.20\""), "discount shown");
        eq(true, choc.contains("\"total_paid\":\"£3.07\"") && choc.contains("\"total_quantity\":3"), "totals");
        eq(true, choc.contains("\"today\":\"" + today + "\""), "today's date given for 'today' questions");
        eq(true, choc.contains("Awaiting statement"), "the payment the bill belongs to");
        String anyShop = billTool.apply("{\"name\":\"list_bill_items\",\"arguments\":{\"items\":\"chocolate\"}}");
        eq(true, anyShop.contains("\"lines_found\":3") && anyShop.contains("Chocolate buttons"), "every shop when none is named");
        eq(true, anyShop.indexOf("Hazelnut") < anyShop.indexOf("Chocolate buttons"), "newest first");
        eq(true, billTool.apply("{\"name\":\"list_bill_items\",\"arguments\":{\"shops\":[\"aldi\"]}}").contains("No bill lines match"),
                "nothing found is said plainly");
        eq(true, billTool.apply("{\"name\":\"list_bill_items\",\"arguments\":{\"limit\":1}}").contains("\"shown\":1"),
                "limit keeps totals for every match");

        // Food types: rough kinds of food from the item names, more than one where both fit
        java.util.function.Function<String, List<String>> kind = FoodTypes::of;
        eq(List.of("protein"), kind.apply("Chicken Thighs 1kg"), "meat is protein");
        eq(List.of("protein"), kind.apply("CHKN BRST FILLETS"), "till short form of chicken");
        eq(List.of("protein"), kind.apply("Free Range Eggs x12"), "eggs are protein");
        eq(List.of("protein"), kind.apply("Salmon Fillets"), "fish is protein");
        eq(List.of("greens", "vegetables"), kind.apply("Baby Spinach 200g"), "leafy greens are vegetables too");
        eq(List.of("greens", "vegetables"), kind.apply("Methi Leaves"), "methi");
        eq(List.of("vegetables"), kind.apply("Baked Beans 4pk"), "beans are vegetables");
        eq(List.of("vegetables"), kind.apply("Green Beans"), "green beans are not leafy greens");
        eq(List.of("dairy", "drinks"), kind.apply("WHOLE MILK 4 PINT"), "milk is dairy and a drink");
        eq(List.of("dairy"), kind.apply("Firm Tofu"), "tofu counts as dairy");
        eq(List.of("grains"), kind.apply("Red Lentils 1kg"), "lentils are grains");
        eq(List.of("grains"), kind.apply("Basmati Rice 5kg"), "rice");
        eq(List.of("grains", "bakery"), kind.apply("Wholemeal Bread"), "bread is bakery and grains");
        eq(List.of("fruit"), kind.apply("Peaches"), "a plural with es");
        eq(List.of("snacks"), kind.apply("MILK CHOC HAZELNUT 100G"), "milk chocolate is not milk");
        eq(List.of("snacks"), kind.apply("Cheese & Onion Crisps"), "flavoured crisps are only snacks");
        eq(List.of("dairy", "snacks"), kind.apply("Chocolate Yoghurt"), "but chocolate yoghurt is still dairy");
        eq(List.of("drinks"), kind.apply("Oat Milk 1L"), "oat milk is a drink, not dairy");
        eq(List.of("grains"), kind.apply("Chicken Flavour Noodles"), "a flavour is not protein");
        eq(List.of("household"), kind.apply("Lemon Washing Up Liquid"), "household, whatever it smells of");
        eq(List.of(), kind.apply("Tomato Ketchup"), "ketchup: other");
        eq(List.of(), kind.apply("Gift Bag"), "unknown: other");

        // "how much protein did I buy last month?": items, quantities and spend, never grams
        Store foodStore = new Store(dir.resolve("agent-food.db"));
        LocalDate lastMonth = today.minusMonths(1).withDayOfMonth(10);
        foodStore.addAwaiting(lastMonth.toString(), "Lidl", 1235, List.of(
                new Receipts.Line(lastMonth, "Lidl", "Chicken Thighs 1kg", 2, 600, "", 0),
                new Receipts.Line(lastMonth, "Lidl", "Free Range Eggs x12", 1, 285, "", 0),
                new Receipts.Line(lastMonth, "Lidl", "Baby Spinach 200g", 1, 95, "", 0),
                new Receipts.Line(lastMonth, "Lidl", "Whole Milk 4 Pint", 1, 155, "", 0),
                new Receipts.Line(lastMonth, "Lidl", "Gift Bag", 1, 100, "", 0)), false);
        PersonalAgent foodAgent = new PersonalAgent(foodStore, "t".repeat(40));
        java.util.function.Function<String, String> foodTool = toolArgs -> {
            Map<?, ?> r = (Map<?, ?>) ((Map<?, ?>) foodAgent.rpc(Json.parse(
                    "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"list_bill_items\",\"arguments\":"
                            + toolArgs + "}}"))).get("result");
            return (String) ((Map<?, ?>) ((List<?>) r.get("content")).get(0)).get("text");
        };
        String protein = foodTool.apply("{\"types\":[\"protein\"]}");
        eq(true, protein.contains("\"lines_found\":2") && protein.contains("Chicken Thighs") && protein.contains("Eggs")
                && !protein.contains("Spinach"), "protein: the meat and eggs only " + protein);
        eq(true, protein.contains("\"total_paid\":\"£8.85\"") && protein.contains("\"total_quantity\":3"), "protein spend and count");
        String greens = foodTool.apply("{\"types\":[\"Greens\"]}");
        eq(true, greens.contains("\"lines_found\":1") && greens.contains("Spinach"), "greens, however it is written");
        eq(true, foodTool.apply("{\"types\":[\"drinks\"]}").contains("Whole Milk"), "milk among drinks");
        eq(true, foodTool.apply("{\"types\":[\"dairy\"]}").contains("Whole Milk"), "and among dairy");
        eq(true, foodTool.apply("{\"types\":[\"other\"]}").contains("Gift Bag"), "other: items not recognised");
        String everything = foodTool.apply("{}");
        eq(true, everything.contains("{\"type\":\"protein\",\"lines\":2,\"quantity\":3,\"paid\":\"£8.85\"}"),
                "spend for each type " + everything);
        eq(true, everything.contains("\"types\":[\"greens\",\"vegetables\"]"), "each line's types");
        eq(true, foodTool.apply("{\"types\":[\"steak\"]}").startsWith("Error: Unknown food type"), "an unknown type is explained");
        foodStore.setFoodTypes("Gift Bag", List.of("household"));
        eq(true, foodTool.apply("{\"types\":[\"household\"]}").contains("Gift Bag"), "the owner's type wins");
        foodStore.renameProduct("Gift Bag", "Paper gift bag");
        eq(true, foodTool.apply("{\"types\":[\"household\"]}").contains("Paper gift bag"), "and follows a rename");
        Map<String, Object> boughtProtein = foodStore.bought(lastMonth.withDayOfMonth(1), lastMonth.withDayOfMonth(28), Set.of(), "", "protein");
        eq(885L, boughtProtein.get("pence"), "the dashboard's protein total");
        eq(true, boughtProtein.get("types").toString().contains("type=greens"), "other types still offered to choose");

        // Personal agent budgets: "cap my grocery spend at £300 a month", asked whether it repeats.
        java.time.YearMonth now = java.time.YearMonth.now();
        agentStore.add("HSBC debit", Csv.parse(LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                + ",TESCO STORES MADEUP,-280.00\n", false));
        eq(true, tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}").contains("No budgets are set"), "no budgets at first");
        eq(true, tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"Groceries\",\"amount\":300}}")
                .contains("ask the owner whether the budget repeats"), "repeating or not must be asked");
        for (String words : List.of("Set a groceries budget of 300", "300 a month", "please", "I do not want to spend more than 300", "no more than 300 this month on food"))
            eq(true, tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"Groceries\",\"amount\":300,\"recurring\":true,\"repeat_words\":\"" + words + "\"}}")
                    .contains("ask the owner whether the budget repeats"), "assumed, not said: " + words);
        eq(true, tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"Groceries\",\"amount\":300,\"recurring\":true,\"repeat_words\":\"no, only October\"}}")
                .contains("don't match recurring"), "the opposite of what was said");
        eq(true, tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}").contains("No budgets are set"), "and nothing was added");
        eq(true, tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"grocery\",\"amount\":300,\"recurring\":true,\"repeat_words\":\"every month\"}}")
                .contains("Did the owner mean Groceries?"), "a near name is checked, not guessed");
        String added = tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"groceries\",\"amount\":300,\"recurring\":true,\"repeat_words\":\"every month\"}}");
        eq(true, added.contains("\"from\":\"" + now + "\"") && added.contains("\"to\":\"" + now.plusMonths(11) + "\""),
                "repeating budget covers 12 months " + added);
        eq(true, added.contains("\"left_this_month\":\"£20.00\""), "this month's use");
        eq(true, added.contains("has used 93% of its £300.00 budget"), "close to the limit is mentioned");
        eq(true, tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"Groceries\",\"amount\":200,\"recurring\":false,\"repeat_words\":\"just this month\"}}")
                .contains("already has a budget"), "no second budget for a category");
        String updated = tool.apply("{\"name\":\"update_budget\",\"arguments\":{\"category\":\"Groceries\",\"amount\":\"£250\"}}");
        eq(true, updated.contains("\"over_by\":\"£30.00\"") && updated.contains("\"to\":\"" + now.plusMonths(11) + "\""),
                "update keeps the months " + updated);
        eq(true, updated.contains("Groceries is over budget this month: £280.00 spent against £250.00"), "over budget reminder");
        eq(true, tool.apply("{\"name\":\"month_summary\",\"arguments\":{\"month\":\"" + now + "\"}}").contains("budget_notices"),
                "reminder rides on every answer");
        Map<?, ?> shown = (Map<?, ?>) ((List<?>) agentStore.summary(now.toString()).get("categories")).stream()
                .filter(c -> "Groceries".equals(((Map<?, ?>) c).get("name"))).findFirst().orElseThrow();
        eq(25000L, shown.get("budget"), "dashboard shows the personal agent's budget");
        eq(null, ((Map<?, ?>) ((List<Object>) (List<?>) agentStore.summary(now.plusMonths(12).toString()).get("categories")).stream()
                .filter(c -> "Groceries".equals(((Map<?, ?>) c).get("name"))).findFirst().orElse((Object) Map.of())).get("budget"),
                "nothing after the 12 months");
        String once = tool.apply("{\"name\":\"add_budget\",\"arguments\":{\"category\":\"Shopping\",\"amount\":50,\"recurring\":false,\"repeat_words\":\"just this month\"}}");
        eq(true, once.contains("\"to\":\"" + now + "\"") && once.contains("\"repeats_monthly\":false"), "one month only");
        eq(false, once.contains("Shopping's"), "a one-month budget is not offered an extension");
        eq(true, tool.apply("{\"name\":\"extend_budget\",\"arguments\":{\"category\":\"Groceries\"}}")
                .contains("\"to\":\"" + now.plusMonths(23) + "\""), "extended by 12 more months");
        // A repeating budget made on the phone that ends this month: the personal agent is told to ask about extending.
        agentStore.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(Map.of("category", "Eating out",
                "pence", 6000L, "first", now.minusMonths(11).toString(), "last", now.toString(), "recurring", 1L,
                "changed", "2026-01-01T00:00:00Z")));
        String ending = tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}");
        eq(true, ending.contains("Eating out's £60.00 monthly budget ends this month (" + now + "). Ask the owner whether to extend it."),
                "ending soon " + ending);
        eq(true, tool.apply("{\"name\":\"extend_budget\",\"arguments\":{\"category\":\"Eating out\",\"months\":6}}")
                .contains("\"to\":\"" + now.plusMonths(6) + "\""), "extended by the months asked");
        eq(false, tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}").contains("Ask the owner whether to extend"),
                "no question once extended");
        eq(true, tool.apply("{\"name\":\"remove_budget\",\"arguments\":{\"category\":\"Groceries\"}}").contains("\"removed\":\"Groceries\""),
                "removed");
        eq(false, tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}").contains("\"category\":\"Groceries\""), "gone from the list");
        eq(true, tool.apply("{\"name\":\"remove_budget\",\"arguments\":{\"category\":\"Groceries\"}}").contains("has no budget to remove"),
                "nothing to remove twice");
        // The phone's older copy does not bring it back; a later change on the phone does.
        Map<String, Object> afterSync = agentStore.syncWithPhone(List.of(), Map.of(), Map.of("Groceries", 30000L), List.of(), List.of(),
                List.of(Map.of("category", "Groceries", "pence", 30000L, "first", now.toString(), "last", now.plusMonths(11).toString(),
                        "recurring", 1L, "changed", "2026-01-01T00:00:00Z")));
        eq(false, afterSync.get("budgets").toString().contains("Groceries"), "removed budget stays removed after a sync");
        eq(true, afterSync.get("budgetList").toString().contains("category=Groceries, pence=0"), "phone is told it was removed");
        agentStore.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(Map.of("category", "Groceries",
                "pence", 32000L, "first", now.toString(), "last", now.plusMonths(11).toString(), "recurring", 1L,
                "changed", "2099-01-01T00:00:00Z")));
        eq(true, tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}").contains("\"per_month\":\"£320.00\""), "newer phone change wins");
        agentStore.setBudget("Groceries", 31000);
        eq(true, tool.apply("{\"name\":\"list_budgets\",\"arguments\":{}}").contains("\"to\":\"" + now.plusMonths(11) + "\""),
                "changing the amount on the dashboard keeps the months");
        eq(true, PersonalAgent.listenAddress("local").isLoopbackAddress(), "listen=local is this computer only");
        eq(true, PersonalAgent.listenAddress(" Local ").isLoopbackAddress(), "listen setting ignores case and spaces");
        for (String wrong : new String[] {"0.0.0.0", "all", "", "192.168.1.5"}) { // made-up addresses; private-check: ok
            try {
                PersonalAgent.listenAddress(wrong);
                eq("refused", "accepted", "listen=" + wrong + " is refused");
            } catch (java.io.IOException e) {
                eq(true, e.getMessage().contains("wsl or local"), "listen=" + wrong + " is refused");
            }
        }
        var agentServer = agent.start(new InetSocketAddress(PersonalAgent.listenAddress("local"), 0));
        try {
            String url = "http://127.0.0.1:" + agentServer.getAddress().getPort() + "/mcp";
            HttpClient agentClient = HttpClient.newHttpClient();
            eq(401, status(agentClient, HttpRequest.newBuilder(URI.create(url)).POST(HttpRequest.BodyPublishers.ofString("{}"))), "no token refused");
            eq(200, status(agentClient, HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + "t".repeat(40))
                    .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))), "token accepted");
        } finally {
            agentServer.stop(0);
        }

        // Phone link: pairing, tokens, and a question answered with a stand-in model.
        Path linkDir = Files.createTempDirectory("link");
        Map<Country, Store> linkStores = App.openAll(linkDir.resolve("link.db"));
        PhoneLink link = new PhoneLink(linkDir, linkStores);
        String print = link.fingerprint();
        eq(print, new PhoneLink(linkDir, linkStores).fingerprint(), "the same key after a restart, so paired phones still trust it");
        eq(false, Files.readString(linkDir.resolve("phone-link.secret")).strip().isEmpty(), "its password is kept");
        PhoneLink.model = prompt -> "{\"from\":\"2026-11-01\",\"to\":\"2026-11-30\",\"categories\":[\"Groceries\"],\"direction\":\"spent\"}";
        var linkServer = link.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        try {
            var trustAll = javax.net.ssl.SSLContext.getInstance("TLSv1.3");
            trustAll.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) { }
                public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) { }
                public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
            }}, null);
            var params = new javax.net.ssl.SSLParameters();
            params.setEndpointIdentificationAlgorithm(null); // the linkClient pins the certificate instead
            HttpClient linkClient = HttpClient.newBuilder().sslContext(trustAll).sslParameters(params).build();
            String base = "https://127.0.0.1:" + linkServer.getAddress().getPort();
            java.util.function.BiFunction<String, String, HttpResponse<String>> post = (path, json) -> {
                try {
                    return linkClient.send(HttpRequest.newBuilder(URI.create(base + path)).POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                            HttpResponse.BodyHandlers.ofString());
                } catch (Exception e) { throw new RuntimeException(e); }
            };
            eq(401, post.apply("/hello", "{}").statusCode(), "unpaired linkClient refused");
            String code = link.newCode().replace(" ", "");
            eq(400, post.apply("/pair", "{\"code\":\"00000000x\"}").statusCode(), "wrong code refused");
            HttpResponse<String> paired = post.apply("/pair", "{\"code\":\"" + code + "\"}");
            eq(200, paired.statusCode(), "pairing");
            String token = (String) ((Map<?, ?>) Json.parse(paired.body())).get("token");
            eq(400, post.apply("/pair", "{\"code\":\"" + code + "\"}").statusCode(), "code works once");
            eq(false, Files.readString(linkDir.resolve("phone-tokens.txt")).contains(token), "token itself not stored");
            HttpResponse<String> linkAnswer = linkClient.send(HttpRequest.newBuilder(URI.create(base + "/ask")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"question\":\"groceries last month\",\"categories\":[\"Groceries\",\"Bills\"],\"today\":\"2026-12-05\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(200, linkAnswer.statusCode(), "question answered");
            eq(true, linkAnswer.body().contains("\"categories\":[\"Groceries\"]"), "filter returned");
            // Each country syncs into its own database; the reply says which countries the laptop keeps apart.
            String payment = "{\"id\":\"%s\",\"date\":\"2026-11-03\",\"account\":\"%s\",\"description\":\"%s\","
                    + "\"pence\":-35000,\"category\":\"Uncategorised\",\"manual\":false,\"source\":\"statement\"}";
            HttpResponse<String> inSync = linkClient.send(HttpRequest.newBuilder(URI.create(base + "/sync")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"country\":\"in\",\"transactions\":["
                            + payment.formatted("aaaaaaaaaaaaaaaaaaaaaaa1", "HDFC savings", "UPI-ZOMATO") + "]}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(200, inSync.statusCode(), "India sync");
            eq(true, inSync.body().contains("\"countries\":[\"uk\",\"in\"]"), "laptop says it keeps UK and India apart");
            HttpResponse<String> ukSync = linkClient.send(HttpRequest.newBuilder(URI.create(base + "/sync")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"transactions\":["
                            + payment.formatted("aaaaaaaaaaaaaaaaaaaaaaa2", "Monzo", "TESCO STORES") + "]}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(200, ukSync.statusCode(), "sync from a phone that sends no country");
            eq(List.of("UPI-ZOMATO"), linkStores.get(Country.INDIA).allLines().stream().map(l -> l.get("description")).toList(),
                    "India payment went to India only");
            eq(List.of("TESCO STORES"), linkStores.get(Country.UK).allLines().stream().map(l -> l.get("description")).toList(),
                    "no country means the UK");
            eq(true, PhoneLink.allowed(InetAddress.getByName("192.168.1.20")), "home network allowed");
            eq(true, PhoneLink.allowed(InetAddress.getByName("100.101.102.103")), "Tailscale allowed");
            eq(false, PhoneLink.allowed(InetAddress.getByName("8.8.8.8")), "internet refused");
        } finally {
            linkServer.stop(0);
        }

        var pair = KeyPairGenerator.getInstance("RSA");
        pair.initialize(2048);
        eq(3, BankCheck.token("app", pair.generateKeyPair().getPrivate()).split("\\.").length, "token shape");

        // ---- money left at the end of a month carries into the next (made-up figures)
        Store flow = new Store(Files.createTempDirectory("spend-flow").resolve("spend.db"));
        flow.add("Monzo", Csv.parse("""
                Transaction ID,Date,Name,Amount,Description
                f1,28/10/2026,Employer,3000.00,SALARY
                f2,29/10/2026,Tesco,-100.00,TESCO STORES
                f3,30/10/2026,Remitly,-400.00,REMITLY
                f4,31/10/2026,Savings pot,-500.00,TO SAVINGS ACCOUNT
                f5,05/11/2026,Tesco,-1400.00,TESCO STORES
                f6,06/11/2026,Friend,80.00,FROM FRIEND
                """, false));
        String toSavings = ((List<?>) flow.summary("2026-10").get("transactions")).stream().map(o -> (Map<?, ?>) o)
                .filter(t -> Long.valueOf(-50000L).equals(t.get("pence"))).map(t -> (String) t.get("id")).findFirst().orElseThrow();
        flow.setCategory(toSavings, "Savings", null);
        Map<String, Object> oct = flow.summary("2026-10"), nov = flow.summary("2026-11");
        eq(0L, oct.get("broughtForward"), "nothing before the first month");
        eq(50000L, oct.get("saved"), "moved to savings in October");
        eq(300000L - 10000 - 40000 - 50000, nov.get("broughtForward"), "October's salary, less spending, India and savings, carries into November");
        eq(0L, nov.get("saved"), "nothing saved in November");
        flow.add("Monzo", Csv.parse("""
                Transaction ID,Date,Name,Amount,Description
                f7,07/11/2026,Savings pot,120.00,FROM SAVINGS ACCOUNT
                """, false));
        String fromSavings = ((List<?>) flow.summary("2026-11").get("transactions")).stream().map(o -> (Map<?, ?>) o)
                .filter(t -> Long.valueOf(12000L).equals(t.get("pence"))).map(t -> (String) t.get("id")).findFirst().orElseThrow();
        flow.setCategory(fromSavings, "Savings", null);
        Map<String, Object> pot = flow.savingsPot();
        eq("38000 50000 12000", pot.get("held") + " " + pot.get("putIn") + " " + pot.get("takenOut"), "current savings: put in less taken out");
        eq("[2026-11 38000, 2026-10 50000]", ((List<?>) pot.get("months")).stream().map(o -> (Map<?, ?>) o)
                .map(m -> m.get("month") + " " + m.get("held")).toList().toString(), "savings at the end of each month, newest first");
        eq(0L, pot.get("start"), "no starting amount unless one is added");
        eq(null, flow.savingsStartForPhone(), "and none is sent to the phone");
        flow.setSavingsStart(100000);
        eq("138000 [138000, 150000]", flow.savingsPot().get("held") + " " + ((List<?>) flow.savingsPot().get("months")).stream()
                .map(o -> ((Map<?, ?>) o).get("held")).toList(), "savings from before the first statement count in every month");
        eq(-12000L, flow.summary("2026-11").get("saved"), "but are not a payment in any of them");
        flow.mergeSavingsStart(Map.of("pence", 5L, "changed", "2026-01-01T00:00:00Z"));
        eq(100000L, flow.savingsPot().get("start"), "an older change from the phone does not win");
        for (Object odd : new Object[] { "x", Map.of("pence", -5L, "changed", "2099-01-01T00:00:00Z"), Map.of("pence", 5L, "changed", "later") })
            flow.mergeSavingsStart(odd);
        eq(100000L, flow.savingsPot().get("start"), "odd ones are skipped");
        flow.mergeSavingsStart(Map.of("pence", 0L, "changed", "2098-01-01T00:00:00Z"));
        eq("38000 0", flow.savingsPot().get("held") + " " + flow.savingsStartForPhone().get("pence"), "removed on the phone, so removed here");
        eq(-12000L, flow.summary("2026-11").get("saved"), "a month that took savings out");
        eq(8000L, flow.summary("2026-11").get("income"), "money back from savings is not income");
        eq(false, flow.categoryList().stream().anyMatch(c -> "Savings".equals(c.get("name")) && "spend".equals(c.get("kind"))),
                "Savings is not spending");

        // Gift cards leave the bank when bought; what they (or withdrawn cash) pay for later does not leave it again.
        Store cards = older(Files.createTempDirectory("spend-cards").resolve("spend.db"));
        cards.add("Monzo", Csv.parse("""
                Transaction ID,Date,Name,Amount,Description
                g1,01/10/2026,Employer,1000.00,SALARY
                g2,02/10/2026,Voucherstore,-80.00,VOUCHERSTORE
                g3,03/10/2026,Cash,-20.00,CASH WITHDRAWAL
                g4,05/11/2026,Tesco,-100.00,TESCO STORES
                """, false));
        cards.addGiftPayment("2026-10-10", "Iceland", 3000, List.of());
        cards.addAwaiting("2026-10-11", "Market", 500, List.of(), true);
        Map<String, Object> cardMonth = cards.summary("2026-10");
        eq(8000L, cardMonth.get("giftCardsBought"), "gift cards bought in October");
        eq(5500L, cardMonth.get("total"), "spending still counts the gift card, the cash taken out and the cash bill");
        eq(90000L, cardMonth.get("carriedForward"), "carried forward is what the bank has");
        eq(90000L, cards.summary("2026-11").get("broughtForward"), "and is what November starts with");
        eq(80000L, cards.summary("2026-11").get("carriedForward"), "less November's spending");

        // A bill paid part by gift card, part by bank card: two amounts, and the statement replaces only one.
        Map<String, Object> part = Bill.fromText("""
                Iceland
                QTY DESCRIPTION AMOUNT SAVING
                1 LARGE EGGS 6 PACK £4.00 £0.00
                1 GARDEN PEAS 900G £6.00 £0.00
                BALANCE DUE £10.00
                TENDERS:
                Gift Card £4.00
                Credit/Debit Cards £6.00
                MasterCard
                TOTAL: £6.00
                03/12/2026 18:57
                """);
        eq(400L, part.get("gift"), "the gift card's part");
        eq("card", part.get("tender"), "the rest by bank card");
        eq(1000L, part.get("total"), "the whole bill");
        Store halves = new Store(Files.createTempDirectory("spend-halves").resolve("spend.db"));
        part.put("date", "2026-10-12"); part.put("shop", "Iceland");
        java.util.function.Supplier<Map<Object, Object>> held = () -> {
            Map<Object, Object> out = new TreeMap<>();
            for (var l : halves.allLines()) out.merge(l.get("account"), l.get("pence"), (a, b) -> (Long) a + (Long) b);
            return out;
        };
        eq("saved", halves.saveBill(part).get("status"), "a split bill is added");
        eq(Map.of(Store.AWAITING, -600L, Store.GIFT_ACCOUNT, -400L), held.get(), "as two payments");
        eq("already", halves.saveBill(part).get("status"), "once");
        halves.add("HSBC debit", Csv.parse("13/10/2026,ICELAND MADEUP,-6.00\n", false));
        eq(Map.of("HSBC debit", -600L, Store.GIFT_ACCOUNT, -400L), held.get(), "the statement replaces the bank's part only");
        eq(1000L, halves.summary("2026-10").get("total"), "counted once in all");
        eq("already", halves.saveBill(part).get("status"), "and still only once after the statement");
        String bankPart = (String) halves.linesForPhone().stream().filter(l -> l.get("account").equals("HSBC debit")).findFirst().orElseThrow().get("id");
        eq(400L, halves.giftParts().get(bankPart).get("value"), "listed as one payment with its gift card part");
        halves.setCategory(bankPart, "Shopping", "");
        eq(List.of("Shopping", "Shopping"), halves.linesForPhone().stream().map(l -> l.get("category")).toList(), "with one category");
        joinedGiftCards();
        ordersAndDates();
        correctedBill();
        correctedShop();
        severalGiftCards();
        // Waiting without a date: the payment you choose takes the items, and the gift card part follows.
        halves.add("HSBC debit", Csv.parse("20/10/2026,BOOTS,-7.00\n", false));
        halves.saveBill(Store.map("shop", "Boots", "date", "", "total", 1250L, "tender", "card", "gift", 550L, "items",
                List.of(Store.map("name", "Soap", "quantity", 1, "pence", 1250L))));
        var toCheck = (Map<?, ?>) ((List<?>) halves.summary("2026-10").get("unmatchedBills")).get(0);
        String boots = (String) halves.linesForPhone().stream().filter(l -> l.get("description").equals("BOOTS")).findFirst().orElseThrow().get("id");
        List<Receipts.Line> soap = List.of(new Receipts.Line(java.time.LocalDate.now(), "", "Soap", 1, 1250, "", 0));
        halves.attachWaiting((String) toCheck.get("id"), boots, soap);
        eq(-950L, held.get().get(Store.GIFT_ACCOUNT), "its gift card part is added");
        eq(0, ((List<?>) halves.summary("2026-10").get("unmatchedBills")).size(), "nothing left to check");
        halves.setItems(boots, soap, false); // its items add up to more than the bank payment, and can still be corrected

        System.out.println("All " + checks + " checks passed.");
    }

    /** The gift card part of a bill goes on the card of exactly its value. */
    private static void joinedGiftCards() throws Exception {
        java.util.function.Function<String, Store> made = labels -> {
            try {
                Store s = older(Files.createTempDirectory("spend-exact").resolve("spend.db"));
                s.add("HSBC debit", Csv.parse("01/09/2026,VOUCHERSTORE A,-20.00\n02/09/2026,VOUCHERSTORE B,-10.00\n03/09/2026,VOUCHERSTORE C,-10.00\n"
                        + "13/10/2026,AMZN MKTPLACE,-30.00\n", false));
                String[] names = labels.split(",");
                for (var c : s.giftCards()) {
                    int n = ((String) c.get("description")).charAt(13) - 'A';
                    s.setGiftCard((String) c.get("id"), n == 0 ? 5000 : 1000, names[n]);
                }
                return s;
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        };
        Map<String, Object> bill = Store.map("shop", "Amazon", "date", "2026-10-12", "total", 4000L, "tender", "", "gift", 1000L,
                "items", List.of(Store.map("name", "Lamp", "quantity", 1, "pence", 4000L)));
        java.util.function.Function<Store, String> used = s -> s.giftCards().stream().filter(c -> !((List<?>) c.get("uses")).isEmpty())
                .map(c -> c.get("label") + " " + c.get("date")).toList().toString();
        for (String[] c : new String[][] {
                {"Amazon card,Tesco card,Amazon card", "[Amazon card 2026-09-03]", "the shop's card of that value, not its larger one"},
                {"Amazon card,Unknown shop gift card,Gift card", "[Unknown shop gift card 2026-09-02]", "a card with no shop's name, the oldest"},
                {"Tesco card,Tesco card,Iceland card", "[]", "never another shop's"},
                {"Amazon card,Tesco card,Tesco card", "[Amazon card 2026-09-01]", "otherwise the shop's card with enough on it"}}) {
            Store s = made.apply(c[0]);
            eq("saved", s.saveBill(new java.util.HashMap<>(bill)).get("status"), "matched to a payment the bank calls AMZN");
            eq(c[1], used.apply(s), c[2]);
            eq(1, s.giftParts().size(), "one payment");
        }
        // Taken off its card by hand, it stays off.
        Store s = made.apply("Tesco card,Amazon card,Amazon card");
        s.saveBill(new java.util.HashMap<>(bill));
        s.undoGiftUse((String) s.giftParts().values().iterator().next().get("id"));
        s.add("HSBC debit", Csv.parse("20/10/2026,CORNER SHOP,-1.00\n", false));
        eq("[]", used.apply(s), "not put back on a card");
        eq(1, s.giftParts().size(), "and still one payment");
        // A bill read on the phone before this version: joined and put on its card when it syncs.
        Store synced = made.apply("Tesco card,Amazon card,Tesco card");
        String main = (String) synced.linesForPhone().stream().filter(l -> l.get("description").equals("AMZN MKTPLACE")).findFirst().orElseThrow().get("id");
        synced.syncWithPhone(List.of(Store.map("id", "a".repeat(24), "date", "2026-10-12", "account", Store.GIFT_ACCOUNT, "description", "Amazon",
                "pence", -1000L, "category", "Uncategorised", "manual", false, "source", "manual")), Map.of(), Map.of(), List.of(),
                List.of(Store.map("transaction_id", main, "name", "Lamp", "quantity", 1L, "pence", 4000L, "saved", 0L)));
        eq("a".repeat(24), synced.giftParts().get(main).get("id"), "an earlier split bill is one payment");
        eq("[Amazon card 2026-09-02]", used.apply(synced), "on its card");
    }

    /** Money that went out and came back is marked, and counts neither as spending nor as income. */
    static void refundsLeftOut() throws Exception {
        Path file = Files.createTempDirectory("spend-refunds").resolve("spend.db");
        Store s = new Store(file);
        s.add("Made up credit card", Csv.parse("Date,Description,Amount\n05/10/2026,STREAMCO.COM IRL,-90.00\n08/10/2026,SHOPPO.COM,-50.00\n09/10/2026,TESCO STORES,-20.00\n"
                + "10/11/2026,STREAMCO.COM IRL,90.00\n12/10/2026,SHOPPO.COM,15.00\n", false));
        s.add("Monzo", Csv.parse("Date,Description,Amount\n01/10/2026,SALARY,1000.00\n06/10/2026,MADEUP FRIEND (P2P Payment),-30.00\n20/10/2026,MADEUP FRIEND (P2P Payment),30.00\n", false));
        java.util.function.BiFunction<String, Long, String> id = (who, pence) -> (String) s.linesForPhone().stream()
                .filter(l -> ((String) l.get("description")).startsWith(who) && l.get("pence").equals(pence)).findFirst().orElseThrow().get("id");
        for (String[] c : new String[][] {{"STREAMCO", "9000"}, {"MADEUP", "3000"}, {"SALARY", "100000"}}) s.setCategory(id.apply(c[0], Long.parseLong(c[1])), "Income", "");
        for (String[] c : new String[][] {{"STREAMCO", "-9000"}, {"SHOPPO", "-5000"}, {"SHOPPO", "1500"}, {"MADEUP", "-3000"}}) s.setCategory(id.apply(c[0], Long.parseLong(c[1])), "Shopping", "");
        java.util.function.Function<String, String> flow = m -> { var d = s.summary(m); return d.get("total") + " out, " + d.get("income") + " in, " + d.get("carriedForward") + " left"; };
        eq("8500 out, 103000 in, 85500 left", flow.apply("2026-10"), "the subscription left out, the shop at what was kept, the friend untouched");
        eq("0 out, 0 in, 94500 left", flow.apply("2026-11"), "the money coming back is no income, but it is in the account");
        eq(-9000L, s.summary("2026-10").get("refundTiming"), "why October's flow differs");
        eq(6500L, ((List<?>) s.summary("2026-10").get("categories")).stream().map(c -> (Map<?, ?>) c).filter(c -> "Shopping".equals(c.get("name"))).findFirst().orElseThrow().get("pence"), "its category");
        eq(85500L, s.savings(java.time.LocalDate.parse("2026-11-30")).get("total"), "Monzo is imported to 20 October: the refund was not back yet");
        eq(2, ((List<?>) s.summary("2026-10").get("refunds")).size(), "both marked");
        eq("[2026-10 8500]", ((List<?>) s.find(new Query(null, null, List.of(), List.of(), List.of(), false, "month")).get("groups")).stream().map(g -> (Map<?, ?>) g)
                .filter(g -> !g.get("pence").equals(0L)).map(g -> g.get("name") + " " + g.get("pence")).toList().toString(), "and asked for");
        // By hand: the friend's was one after all; then the subscription's was not.
        s.setRefund(id.apply("MADEUP", 3000L), id.apply("MADEUP", -3000L));
        eq("5500 out, 100000 in, 85500 left", flow.apply("2026-10"), "linked by hand");
        s.setRefund(id.apply("STREAMCO", 9000L), "");
        eq("0 out, 9000 in, 94500 left", flow.apply("2026-11"), "not a refund: income again");
        eq("14500 out, 100000 in, 85500 left", flow.apply("2026-10"), "and the payment spending");
        eq(List.of(id.apply("STREAMCO", 9000L)), s.refundOptions(id.apply("STREAMCO", -9000L)).stream().map(o -> o.get("id")).toList(), "it can still be chosen");
        for (String[] c : new String[][] {{id.apply("STREAMCO", -9000L), "", "Choose money you received."}, {id.apply("STREAMCO", 9000L), id.apply("SALARY", 100000L), "Choose a payment you made."},
                {id.apply("SHOPPO", 1500L), "gone", "Choose a payment you made."}, {id.apply("SALARY", 100000L), id.apply("TESCO", -2000L), "That was received before the payment was made."}}) {
            String said = "";
            try { s.setRefund(c[0], c[1]); } catch (IllegalArgumentException e) { said = e.getMessage(); }
            eq(c[2], said, c[2]);
        }
        // The phone's newer choice wins, an older one does not, and it may know a payment by another id.
        s.mergeRefunds(List.of(Store.map("refund", "0".repeat(24), "refundIs", "2026-11-10|9000", "payment", id.apply("STREAMCO", -9000L), "changed", "2099-01-01T00:00:00.000Z"),
                Store.map("refund", id.apply("MADEUP", 3000L), "payment", "", "changed", "2001-01-01T00:00:00.000Z"),
                Store.map("refund", "1".repeat(24), "refundIs", "2026-11-10|1", "payment", "", "changed", "2099-01-01T00:00:00.000Z"), "odd"));
        eq("0 out, 0 in, 94500 left", flow.apply("2026-11"), "from the phone");
        eq("5500 out, 100000 in, 85500 left", flow.apply("2026-10"), "the older one left alone");
        eq(2, s.refundsForPhone().size(), "the phone gets both choices");
        // A database from before refunds: its views are made again, once.
        String now = flow.apply("2026-10");
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file); var st = c.createStatement()) {
            for (String v : List.of("spend_by_category_month", "spend_by_merchant_month", "spend_lines")) st.execute("DROP VIEW " + v);
            st.execute("DROP TABLE refunds");
            st.execute("CREATE VIEW spend_lines AS SELECT t.id, t.date, substr(t.date, 1, 7) AS month, t.pence, t.description, t.categorised_by, a.name AS account, m.name AS merchant, "
                    + "c.name AS category, c.kind, p.name AS parent FROM transactions t JOIN accounts a ON a.id = t.account_id JOIN merchants m ON m.id = t.merchant_id "
                    + "JOIN categories c ON c.id = t.category_id LEFT JOIN categories p ON p.id = c.parent_id");
        }
        var again = new Store(file).summary("2026-10");
        eq(now, again.get("total") + " out, " + again.get("income") + " in, " + again.get("carriedForward") + " left", "an older database is brought up to date");
    }

    static void paidBackCards() throws Exception {
        // A friend paid you back for a card: only its price is taken from what they sent.
        Store friends = older(Files.createTempDirectory("spend-back").resolve("spend.db"));
        friends.add("Monzo", Csv.parse("Date,Description,Amount\n01/09/2026,VOUCHERSTORE,-80.00\n03/09/2026,VOUCHERSTORE,-80.00\n05/09/2026,VOUCHERSTORE,-80.00\n"
                + "10/09/2026,MADEUP FRIEND,195.50\n12/09/2026,MADEUP COUSIN,80.00\n13/09/2026,MADEUP SHOP,-10.00\n", false));
        java.util.function.IntFunction<Map<String, Object>> bought = day -> friends.giftCards().stream().filter(c -> c.get("date").equals("2026-09-0" + day)).findFirst().orElseThrow();
        java.util.function.Function<String, String> sent = who -> (String) friends.linesForPhone().stream().filter(l -> l.get("description").equals(who)).findFirst().orElseThrow().get("id");
        String first = (String) bought.apply(1).get("id"), second = (String) bought.apply(3).get("id"), last = (String) bought.apply(5).get("id");
        java.util.function.Supplier<Map<?, ?>> offers = () -> (Map<?, ?>) friends.summary("2026-09").get("giftBack");
        java.util.function.Supplier<Object> total = () -> friends.savings(java.time.LocalDate.parse("2026-09-30")).get("total");
        eq(Map.of(last, sent.apply("MADEUP COUSIN")), offers.get().get("likely"), "the exact price, for the newest card");
        eq(List.of(sent.apply("MADEUP COUSIN"), sent.apply("MADEUP FRIEND")), ((Map<?, ?>) offers.get().get("options")).get(first), "or a larger payment, by hand");
        Object before1 = total.get();
        friends.setCardBack(first, sent.apply("MADEUP FRIEND"));
        eq("0 and MADEUP FRIEND", bought.apply(1).get("left") + " and " + ((Map<?, ?>) bought.apply(1).get("back")).get("description"), "nothing on it is yours");
        eq(before1, total.get(), "what is left over is the same money");
        friends.setCardBack(second, sent.apply("MADEUP FRIEND"));
        String tooMuch = "";
        try { friends.setCardBack(last, sent.apply("MADEUP FRIEND")); } catch (IllegalArgumentException e) { tooMuch = e.getMessage(); }
        eq("Only £35.50 of that payment is left to match.", tooMuch, "two cards took their price");
        try { friends.setCardBack(last, sent.apply("MADEUP SHOP")); } catch (IllegalArgumentException e) { tooMuch = e.getMessage(); }
        eq("Choose money you received.", tooMuch, "not something you paid");
        try { friends.useGiftCard(first, "2026-09-20", "Argos", 100, "Shopping"); tooMuch = "bought"; } catch (IllegalArgumentException e) { tooMuch = "no"; }
        eq("no", tooMuch, "a card that is a friend's buys nothing");
        friends.notCardBack(sent.apply("MADEUP COUSIN"));
        eq(Map.of(), offers.get().get("likely"), "not suggested again");
        eq(List.of(sent.apply("MADEUP COUSIN")), friends.notCardBacks(), "the phone is told");
        // From the phone, which may know the payment by another id; its day and amount say which it is.
        eq(List.of(), friends.applyGiftActions(List.of(Store.map("kind", "back", "card", last, "payment", "0".repeat(24), "label", "2026-09-12|8000"),
                Store.map("kind", "back", "card", second, "payment", "", "label", ""))), "from the phone");
        eq("MADEUP COUSIN and null", ((Map<?, ?>) bought.apply(5).get("back")).get("description") + " and " + bought.apply(3).get("back"), "one matched, one taken off");
        eq(List.of(), friends.notCardBacks(), "saying yes takes back the no");
        eq(8000L, bought.apply(3).get("paid"), "the card itself is unchanged");
        eq(1, friends.applyGiftActions(List.of(Store.map("kind", "back", "card", second, "payment", "0".repeat(24), "label", "2026-09-12|7"))).size(), "an unknown payment");
    }

    /** The gift card part of a bill may take several cards: this month's, then for more than one card's worth last month's. */
    private static void severalGiftCards() throws Exception {
        Path file = Files.createTempDirectory("spend-cards").resolve("spend.db");
        // Cards worth 100.00 bought for 80.00: two in October, three in November (one after the bill), one in September.
        String csv = "03/09/2026,FRIEND A,-80.00\n04/10/2026,FRIEND B,-80.00\n20/10/2026,FRIEND C,-80.00\n05/11/2026,FRIEND D,-80.00\n"
                + "10/11/2026,FRIEND E,-80.00\n28/11/2026,FRIEND F,-80.00\n21/11/2026,GADGETSHOP ONLINE,-4.50\n";
        java.util.function.Function<Path, Store> made = f -> {
            try {
                Store s = new Store(f);
                s.add("HSBC debit", Csv.parse(csv, false));
                for (var l : s.linesForPhone()) if (((String) l.get("description")).startsWith("FRIEND")) {
                    s.setCategory((String) l.get("id"), "Gift cards", "");
                    s.setGiftCard((String) l.get("id"), 10000, "one4all");
                }
                return s;
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        };
        // The items are misread, so their sum says nothing about the two parts.
        java.util.function.Function<Long, Map<String, Object>> bill = gift -> new java.util.HashMap<>(Store.map("shop", "Gadgetshop", "date", "2026-11-20",
                "total", gift + 450, "tender", "", "gift", gift, "items", List.of(Store.map("name", "Monitor", "quantity", 1, "pence", 450L))));
        java.util.function.Function<Store, String> used = s -> s.giftCards().stream().filter(c -> (Long) c.get("used") > 0)
                .map(c -> ((String) c.get("date")).substring(5) + "=" + c.get("used")).sorted().toList().toString();
        for (Object[] c : new Object[][] {
                {30000L, "[10-04=10000, 11-05=10000, 11-10=10000]", 24000L, "this month's two, then last month's"},
                {35000L, "[10-04=10000, 10-20=5000, 11-05=10000, 11-10=10000]", 28000L, "part of the last one"},
                {6000L, "[11-05=6000]", 4800L, "one card is enough"},
                {45000L, "[]", 45000L, "more than those two months' cards hold: you choose"}}) {
            Store s = made.apply(Files.createTempDirectory("spend-cards").resolve("spend.db"));
            var r = s.saveBill(bill.apply((Long) c[0]));
            eq("saved", r.get("status"), "matched to the 4.50");
            eq(c[1], used.apply(s), (String) c[3]);
            var part = s.giftParts().values().iterator().next();
            eq(c[0] + " " + c[2], part.get("value") + " " + part.get("cost"), "one payment; what the cards cost is known");
            eq(1, s.giftParts().size(), "joined though the items are misread");
        }
        Store s = made.apply(file);
        s.saveBill(bill.apply(30000L));
        String part = (String) s.giftParts().values().iterator().next().get("id");
        eq("3 × one4all", s.giftParts().values().iterator().next().get("card"), "says which cards");
        eq(1L, s.linesForPhone().stream().filter(l -> Store.GIFT_ACCOUNT.equals(l.get("account"))).count(), "one gift card payment");
        eq(-450L, s.linesForPhone().stream().filter(l -> ((String) l.get("description")).startsWith("GADGETSHOP O")).findFirst().orElseThrow().get("pence"), "the bank card's is only what it paid");
        eq("already", s.saveBill(bill.apply(30000L)).get("status"), "read again");
        eq("[10-04=10000, 11-05=10000, 11-10=10000]", used.apply(s), "and not taken twice");
        String main = s.giftParts().keySet().iterator().next();
        eq(part, s.ordersForPhone().stream().filter(o -> main.equals(o.get("transaction_id"))).findFirst().orElseThrow().get("part"), "the phone is told");
        // Worth 200.00, not 100.00: the same 100.00 of it then cost half as much. What was bought stays the same.
        String first = (String) s.giftCards().stream().filter(c -> "2026-10-04".equals(c.get("date"))).findFirst().orElseThrow().get("id");
        eq(List.of(), s.applyGiftActions(List.of(Store.map("kind", "value", "card", first, "label", "20000"))), "its worth set on the phone");
        eq(20000L, s.giftParts().values().iterator().next().get("cost"), "80 + 80 + 40");
        eq(-30000L, s.linesForPhone().stream().filter(l -> part.equals(l.get("id"))).findFirst().orElseThrow().get("pence"), "at its full value all along");
        eq("one4all", s.giftCards().stream().filter(c -> first.equals(c.get("id"))).findFirst().orElseThrow().get("label"), "its name is kept");
        eq(1, s.applyGiftActions(List.of(Store.map("kind", "value", "card", first, "label", "9999"))).size(), "not less than was spent with it");
        s.setGiftCard(first, 10000, "one4all");
        eq(24000L, s.giftParts().values().iterator().next().get("cost"), "and back");
        s.undoGiftUse(part);
        eq("[]", used.apply(s), "undone from every card");
        eq(-30000L, s.linesForPhone().stream().filter(l -> part.equals(l.get("id"))).findFirst().orElseThrow().get("pence"), "back at its full value");
        // Sent by the phone, which joined them: this laptop finds the cards.
        Store synced = made.apply(Files.createTempDirectory("spend-cards").resolve("spend.db"));
        String shop = (String) synced.linesForPhone().stream().filter(l -> ((String) l.get("description")).startsWith("GADGET")).findFirst().orElseThrow().get("id");
        synced.mergeOrders(List.of(Store.map("transaction_id", shop, "dates", "", "bills", 1L, "part", "b".repeat(24), "changed", "2026-12-01T00:00:00Z")));
        synced.syncWithPhone(List.of(Store.map("id", "b".repeat(24), "date", "2026-11-20", "account", Store.GIFT_ACCOUNT, "description", "Gadgetshop",
                "pence", -30000L, "category", "Uncategorised", "manual", false, "source", "manual")), Map.of(), Map.of(), List.of(), List.of());
        eq("[10-04=10000, 11-05=10000, 11-10=10000]", used.apply(synced), "found at the sync");
        // The gift card line was not read at all: 130.00 short of the shop's only payment, the statements being in.
        Map<String, Object> unread = new java.util.HashMap<>(Store.map("shop", "Gadgetshop", "date", "2026-11-20", "total", 13450L, "tender", "", "gift", 0L,
                "items", List.of(Store.map("name", "Monitor", "quantity", 1, "pence", 13450L))));
        Store short1 = made.apply(Files.createTempDirectory("spend-cards").resolve("spend.db"));
        var found = short1.saveBill(unread);
        eq(true, ((String) found.get("note")).contains("£130.00 is counted as paid by gift card"), "says so: " + found.get("note"));
        eq(13000L, short1.giftParts().values().iterator().next().get("value"), "the rest is the gift cards'");
        eq("[11-05=10000, 11-10=3000]", used.apply(short1), "and comes off them");
        eq(0L, short1.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).count(), "nothing left waiting");
        long lines = short1.linesForPhone().size();
        eq("already", short1.saveBill(unread).get("status"), "read again, still once");
        eq(lines, (long) short1.linesForPhone().size(), "and nothing added");
        eq(true, ((List<?>) short1.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), List.of()).get("items")).stream()
                .map(i -> ((Map<?, ?>) i).get("transaction_id")).toList().equals(List.copyOf(short1.giftParts().keySet())), "the bank's payment has the items");
        unread.put("total", 13475L);
        unread.put("items", List.of(Store.map("name", "Monitor", "quantity", 1, "pence", 13475L)));
        Store odd = made.apply(Files.createTempDirectory("spend-cards").resolve("spend.db"));
        odd.saveBill(unread);
        eq(0, odd.giftParts().size(), "not a whole number of pounds: another purchase, left waiting");
        // Grocery cards and shopping cards apart: the shop named, else where it was used, else where it was bought.
        Store kinds = older(Files.createTempDirectory("spend-cards").resolve("spend.db"));
        kinds.add("HSBC debit", Csv.parse("""
                01/11/2026,PERKSATWORK,-10.00
                02/11/2026,PERKSATWORK,-20.00
                03/11/2026,PERKSATWORK,-30.00
                04/11/2026,VOUCHERSTORE,-40.00
                05/11/2026,VOUCHERSTORE,-50.00
                """, false));
        java.util.function.IntFunction<Map<String, Object>> cardOn = day -> kinds.giftCards().stream()
                .filter(c -> c.get("date").equals("2026-11-0" + day)).findFirst().orElseThrow();
        java.util.function.Supplier<String> groups = () -> java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(d -> ((String) cardOn.apply(d).get("group")).substring(0, 1)).toList().toString();
        eq("[g, g, g, s, s]", groups.get(), "by where they were bought");
        kinds.setGiftCard((String) cardOn.apply(2).get("id"), 2000, "Amazon gift card");
        kinds.setGiftCard((String) cardOn.apply(4).get("id"), 5000, "Waitrose card");
        kinds.useGiftCard((String) cardOn.apply(3).get("id"), "2026-11-10", "Argos", 500, "Shopping");
        eq("[g, s, s, g, s]", groups.get(), "a shop's name says more");
        String fifth = (String) cardOn.apply(5).get("id");
        eq(List.of(), kinds.applyGiftActions(List.of(Store.map("kind", "kind", "card", fifth, "label", "groceries"))), "moved on the phone");
        eq("[g, s, s, g, g]", groups.get(), "your choice wins");
        eq(1, kinds.applyGiftActions(List.of(Store.map("kind", "kind", "card", fifth, "label", "other"))).size(), "only the two kinds");
        kinds.setCardKind(fifth, "");
        eq("[g, s, s, g, s]", groups.get(), "and back to working it out");
        // Old cards marked as used up: nothing left on them, and nothing added to spending.
        String third = (String) cardOn.apply(3).get("id"), oldest = (String) cardOn.apply(1).get("id");
        long rest = (Long) cardOn.apply(3).get("left"), count = kinds.linesForPhone().size();
        kinds.setCardsUsed(List.of(oldest, third), "2026-11-20");
        eq("0 and " + rest, cardOn.apply(3).get("left") + " and " + cardOn.apply(3).get("rest"), "used up, though not on what");
        eq(count, (long) kinds.linesForPhone().size(), "no payment is made up");
        String late = "";
        try { kinds.useGiftCard(third, "2026-11-21", "Argos", 100, "Shopping"); } catch (IllegalArgumentException e) { late = e.getMessage(); }
        eq("This card was marked as used up by then. Put it back first.", late, "a purchase after it was used up");
        kinds.useGiftCard(third, "2026-11-20", "Argos", 100, "Shopping");
        eq(rest - 100, cardOn.apply(3).get("rest"), "one from before then still comes off it");
        eq(List.of(), kinds.applyGiftActions(List.of(Store.map("kind", "used", "card", third, "label", ""), Store.map("kind", "used", "card", fifth, "label", "2026-11-30"))), "from the phone");
        eq(rest - 100 + " and 0", cardOn.apply(3).get("left") + " and " + cardOn.apply(5).get("left"), "one put back, one used up");
        eq(2, kinds.applyGiftActions(List.of(Store.map("kind", "used", "card", fifth, "label", "soon"), Store.map("kind", "used", "card", "nope", "label", ""))).size(), "neither is possible");
        paidBackCards();
        refundsLeftOut();
        // A database from before payments could take several cards.
        Path old = Files.createTempDirectory("spend-cards").resolve("spend.db");
        Store before = made.apply(old);
        before.saveBill(bill.apply(6000L));
        String cards = Json.write(before.giftCards());
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + old); var st = c.createStatement()) {
            st.execute("CREATE TABLE g (transaction_id TEXT PRIMARY KEY, card_id TEXT NOT NULL, value INTEGER NOT NULL, shop TEXT NOT NULL)");
            st.execute("INSERT INTO g SELECT transaction_id, card_id, value, shop FROM gift_uses");
            st.execute("DROP TABLE gift_uses");
            st.execute("ALTER TABLE g RENAME TO gift_uses");
            st.execute("UPDATE transactions SET pence = -4800 WHERE id IN (SELECT transaction_id FROM gift_uses)"); // what it cost, as was kept then
        }
        eq(cards, Json.write(new Store(old).giftCards()), "upgraded with every purchase and cost kept");
        eq(cards, Json.write(new Store(old).giftCards()), "only once");
        eq(List.of(-6000L), new Store(old).linesForPhone().stream().filter(l -> Store.GIFT_ACCOUNT.equals(l.get("account"))).map(l -> l.get("pence")).toList(),
                "what was bought now counts at its full value");
    }

    /** Bills keep their order date, and several charged as one go to that payment. */
    /** The year was read wrongly, and the "Visa" that paid the rest was a gift card as well. */
    private static void correctedBill() throws Exception {
        Store s = new Store(Files.createTempDirectory("spend-dates").resolve("spend.db"));
        s.add("Monzo", Csv.parse("02/11/2026,TESCO STORES,-5.00\n03/11/2026,GADGETSHOP,-7.00\n", false));
        java.util.function.Function<String, Map<String, Object>> bill = date -> new HashMap<>(Store.map("shop", "Gadgetshop", "date", date, "total", 30000L, "tender", "",
                "gift", 25000L, "items", List.of(Store.map("name", "Monitor", "quantity", 1, "pence", 30000L))));
        s.saveBill(bill.apply("2026-11-20"));
        java.util.function.Function<String, Map<String, Object>> of = account -> s.linesForPhone().stream().filter(l -> account.equals(l.get("account"))).findFirst().orElseThrow();
        String main = (String) of.apply(Store.AWAITING).get("id"), part = (String) of.apply(Store.GIFT_ACCOUNT).get("id");
        s.setDate(main, "2025-11-20");
        eq("2025-11-20 and 2025-11-20", of.apply(Store.AWAITING).get("date") + " and " + of.apply(Store.GIFT_ACCOUNT).get("date"), "both parts are moved");
        eq(1L, ((List<?>) s.summary("2025-11").get("items")).stream().count(), "with what was bought");
        s.paidByGiftCard(main);
        eq(0L, s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).count(), "nothing waits for a statement");
        eq(part, s.giftParts().get(main).get("id"), "still one payment");
        eq(1, s.giftParts().size(), "and not each other's");
        eq(30000L, s.unlinkedGiftPayments().stream().mapToLong(p -> (Long) p.get("value")).sum(), "all of it counts as paid by gift card");
        int lines = s.linesForPhone().size();
        s.saveBill(bill.apply("2025-11-20"));
        s.saveBill(bill.apply("2026-11-20"));
        eq(lines, s.linesForPhone().size(), "read again, with either date: still once");
        eq(1, s.giftParts().size(), "and one payment");
        // An older phone copy does not bring the old date or card back; a newer change on the phone wins.
        s.mergeDates(List.of(Store.map("transaction_id", main, "date", "2024-01-01", "changed", "2026-01-01T00:00:00Z")));
        s.syncWithPhone(List.of(Store.map("id", main, "date", "2026-11-20", "account", Store.AWAITING, "description", "Gadgetshop", "pence", -5000L,
                "category", "Shopping", "manual", false, "source", "manual")), Map.of(), Map.of(), List.of(), List.of());
        Map<String, Object> now = s.linesForPhone().stream().filter(l -> main.equals(l.get("id"))).findFirst().orElseThrow();
        eq("2025-11-20 Gift card", now.get("date") + " " + now.get("account"), "kept");
        eq("Gift card", s.giftMoved().get(main), "told to the phone");
        s.mergeDates(List.of(Store.map("transaction_id", main, "date", "2025-11-19", "changed", "2099-01-01T00:00:00Z")));
        eq("2025-11-19", s.datesForPhone().stream().filter(d -> main.equals(d.get("transaction_id"))).findFirst().orElseThrow().get("date"), "the phone's newer date");
        eq(List.of(), s.applyGiftActions(List.of(Store.map("kind", "paid", "payment", main, "label", "Awaiting statement"))), "undone on the phone");
        eq(main, of.apply(Store.AWAITING).get("id"), "waits again");
        eq(List.of(), s.applyGiftActions(List.of(Store.map("kind", "paid", "payment", main, "label", "Gift card"))), "and said again on the phone");
        eq("Gift card", s.giftMoved().get(main), "a gift card");
        // The bank's own payments keep the bank's date and account.
        String tesco = (String) s.linesForPhone().stream().filter(l -> ((String) l.get("description")).startsWith("TESCO")).findFirst().orElseThrow().get("id");
        for (java.util.concurrent.Callable<Object> t : List.<java.util.concurrent.Callable<Object>>of(() -> s.setDate(tesco, "2026-11-01"), () -> { s.paidByGiftCard(tesco); return null; }, () -> s.setDate(main, "2999-01-01")))
            try { t.call(); eq("refused", "done", "refused"); } catch (IllegalArgumentException refused) { eq(false, refused.getMessage().isEmpty(), "says why"); }
        s.setItems(tesco, List.of(new Receipts.Line(LocalDate.now(), "", "Milk", 1, 500, "", 0)), false);
        s.setDate(tesco, "2026-11-01");
        eq("[2026-11-01]", ((Map<?, ?>) s.summary("2026-11").get("orders")).get(tesco).toString(), "its order date can be corrected");
        eq("2026-11-02", s.linesForPhone().stream().filter(l -> tesco.equals(l.get("id"))).findFirst().orElseThrow().get("date"), "the bank's date stays");
        // Moved to the days of the bank's payment, a waiting bill finds it.
        s.saveBill(new HashMap<>(Store.map("shop", "Gadgetshop", "date", "2026-08-03", "total", 700L, "tender", "card", "gift", 0L,
                "items", List.of(Store.map("name", "Cable", "quantity", 1, "pence", 700L)))));
        s.setDate((String) of.apply(Store.AWAITING).get("id"), "2026-11-03");
        eq(0L, s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).count(), "matched once its date is right");
    }

    /** A shop read wrongly is corrected, here or on the phone, and a bill with none is added once you type it. */
    private static void correctedShop() throws Exception {
        Store s = new Store(Files.createTempDirectory("spend-shops").resolve("spend.db"));
        s.add("Monzo", Csv.parse("15/11/2026,LAMP AND CANDLE EXAMPLETOWN,-7.00\n02/11/2026,TESCO STORES,-5.00\n", false));
        java.util.function.BiFunction<String, String, Map<String, Object>> bill = (shop, date) -> new HashMap<>(Store.map("shop", shop, "date", date, "total", 700L,
                "tender", "card", "gift", 0L, "items", List.of(Store.map("name", "Tea Light", "quantity", 1, "pence", 700L))));
        java.util.function.Supplier<List<Map<String, Object>>> waiting = () -> s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).toList();
        s.saveBill(bill.apply("Acme", "2026-10-14"));
        String id = (String) waiting.get().getFirst().get("id");
        eq("Shop changed to Salt & Pepper.", s.setShop(id, "  Salt &  Pepper "), "says so");
        eq("Salt & Pepper", waiting.get().getFirst().get("description"), "corrected");
        eq("[Salt & Pepper]", s.bought(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31"), Set.of(), "tea light").get("shops").toString()
                .replaceAll("(?i).*(salt[^,}\\]]*).*", "[Salt & Pepper]"), "what was bought is found there");
        for (String shop : List.of("Acme", "Salt & Pepper")) s.saveBill(bill.apply(shop, "2026-10-14"));
        eq(1, waiting.get().size(), "read again, by either name: still once");
        s.mergeShops(List.of(Store.map("transaction_id", id, "shop", "Old", "changed", "2020-01-01T00:00:00Z")));
        eq("Salt & Pepper", waiting.get().getFirst().get("description"), "an older change on the phone does not win");
        s.mergeShops(List.of(Store.map("transaction_id", id, "shop", "Newer", "changed", "2099-01-01T00:00:00Z"), Store.map("transaction_id", "x", "shop", "Bad", "changed", "soon")));
        eq("Newer", waiting.get().getFirst().get("description"), "a newer one does");
        eq("[Newer]", s.shopsForPhone().stream().map(m -> m.get("shop")).toList().toString(), "and is kept for the phone");
        String tesco = (String) s.linesForPhone().stream().filter(l -> ((String) l.get("description")).startsWith("TESCO")).findFirst().orElseThrow().get("id");
        for (java.util.concurrent.Callable<Object> t : List.<java.util.concurrent.Callable<Object>>of(() -> s.setShop(tesco, "Lidl"), () -> s.setShop(id, " "), () -> s.setShop(id, "x".repeat(61)),
                () -> s.addChecked("", bill.apply("Shop", "2999-01-01"))))
            try { t.call(); eq("refused", "done", "refused"); } catch (IllegalArgumentException refused) { eq(false, refused.getMessage().isEmpty(), "says why"); }
        // Given the right name, a waiting bill finds the bank's payment.
        s.saveBill(bill.apply("Acme", "2026-11-14"));
        String wrong = (String) waiting.get().stream().filter(l -> "Acme".equals(l.get("description"))).findFirst().orElseThrow().get("id");
        s.setShop(wrong, "Lamp & Candle Co");
        eq(1, waiting.get().size(), "matched once its shop is right");
        // No shop read: it is kept to be checked, then added with the one you type.
        var held = s.saveBill(bill.apply("", "2026-09-14"));
        eq("review", held.get("status"), "to be checked");
        var filled = bill.apply("Corner Shop", "2026-09-14");
        eq("saved", s.addChecked((String) held.get("id"), filled).get("status"), "added");
        eq("[Corner Shop, Newer]", waiting.get().stream().map(l -> (String) l.get("description")).sorted().toList().toString(), "as a payment");
        eq(0, ((List<?>) s.summary("2026-09").get("unmatchedBills")).size(), "and no longer to be checked");
    }

    private static void ordersAndDates() throws Exception {
        java.util.function.BiFunction<String, Long, Map<String, Object>> bill = (date, pence) -> new java.util.HashMap<>(Store.map(
                "shop", "Amazon", "date", date, "total", pence, "tender", "", "items", List.of(Store.map("name", "Thing " + pence, "quantity", 1, "pence", pence))));
        Store s = new Store(Files.createTempDirectory("spend-orders").resolve("spend.db"));
        s.add("HSBC debit", Csv.parse("02/08/2026,AMAZON* AB1,-41.00\n04/08/2026,TESCO,-5.00\n", false));
        var one = s.saveBill(bill.apply("2026-07-31", 4100L));
        eq("Matched to the HSBC debit payment on 2026-08-02. It is listed on that date, marked as ordered on 2026-07-31.", one.get("note"), "says where it is listed");
        eq("[[2026-07-31]]", ((Map<?, ?>) s.summary("2026-08").get("orders")).values().toString(), "order date kept");
        eq(1, ((List<?>) s.summary("2026-07").get("orderedIn")).size(), "July points to it");
        eq(0, ((List<?>) s.summary("2026-08").get("orderedIn")).size(), "August lists it already");
        for (String[] range : new String[][] {{"2026-07-31", "2026-07-31", "1"}, {"2026-08-02", "2026-08-02", "1"}, {"2026-07-01", "2026-07-30", "0"}})
            eq(range[2], s.billLines(java.time.LocalDate.parse(range[0]), java.time.LocalDate.parse(range[1]), List.of("amazon"), List.of(), 9).get("lines_found").toString(), "found from " + range[0]);
        // Two waiting bills, then the one payment for both.
        s.saveBill(bill.apply("2026-08-09", 4200L));
        s.saveBill(bill.apply("2026-08-10", 3500L));
        s.saveBill(bill.apply("2026-08-10", 900L));
        String before = s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).map(l -> l.get("pence")).sorted().toList().toString();
        eq("[-4200, -3500, -900]", before, "all waiting");
        var phoneCopy = s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).map(l -> {
            Map<String, Object> m = new java.util.HashMap<>(l);
            m.put("source", "manual");
            return m;
        }).toList();
        var phoneItems = (List<?>) s.syncWithPhone(List.of(), Map.of(), Map.of(), List.of(), List.of()).get("items");
        s.add("HSBC debit", Csv.parse("11/08/2026,AMAZON* CD2,-77.00\n", false));
        java.util.function.Supplier<String> waiting = () -> s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).map(l -> l.get("pence")).toList().toString();
        eq("[-900]", waiting.get(), "the two that add up are swapped, the third still waits");
        String paid = (String) s.linesForPhone().stream().filter(l -> "AMAZON* CD2".equals(l.get("description"))).findFirst().orElseThrow().get("id");
        eq("[2026-08-09, 2026-08-10]", ((Map<?, ?>) s.summary("2026-08").get("orders")).get(paid).toString(), "both order dates");
        eq("already", s.saveBill(bill.apply("2026-08-09", 4200L)).get("status"), "one of them uploaded again");
        s.syncWithPhone(phoneCopy, Map.of(), Map.of(), List.of(), phoneItems);
        eq("[-900]", waiting.get(), "or sent again by the phone");
        // The payment is already there when the second bill is added.
        s.add("HSBC debit", Csv.parse("14/08/2026,AMZN MKTP,-14.00\n", false));
        eq("saved", s.saveBill(bill.apply("2026-08-13", 500L)).get("status"), "the second of a pair");
        eq("[]", waiting.get(), "joined at once");
        // Two payments of the same amount: left waiting rather than guessed.
        s.add("HSBC debit", Csv.parse("21/08/2026,AMAZON* E,-30.00\n22/08/2026,AMAZON* F,-30.00\n", false));
        s.saveBill(bill.apply("2026-08-20", 1000L));
        s.saveBill(bill.apply("2026-08-20", 2000L));
        eq("[-1000, -2000]", s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).map(l -> (Long) l.get("pence")).sorted(java.util.Comparator.reverseOrder()).toList().toString(), "two fit: left waiting");
        // The phone's newer note of a date wins; nonsense is ignored.
        s.mergeOrders(List.of(Store.map("transaction_id", paid, "dates", "2026-08-08", "bills", 1L, "changed", "2099-01-01T00:00:00Z"),
                Store.map("transaction_id", paid, "dates", "soon", "bills", 1L, "changed", "2099-02-01T00:00:00Z")));
        eq("[2026-08-08]", ((Map<?, ?>) s.summary("2026-08").get("orders")).get(paid).toString(), "the phone's date");
    }

    private interface Callable {
        void run() throws Exception;
    }

    private static String raw(Path file) throws java.io.IOException {
        return new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    private static int status(HttpClient http, HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    /** The HDFC and CUB readers refuse a statement whose rows do not add up. Made-up statements only. */
    private static void indiaStatements() throws Exception {
        String hdfc = Files.readString(Path.of("test/fixtures/hdfc-statement.txt"));
        String cub = Files.readString(Path.of("test/fixtures/cub-statement.txt"));
        eq(true, HdfcStatement.matches(hdfc) && !CubStatement.matches(hdfc), "an HDFC statement is known as HDFC");
        eq(true, CubStatement.matches(cub) && !HdfcStatement.matches(cub), "a CUB statement is known as CUB");
        List<Csv.Row> rows = HdfcStatement.parse(hdfc);
        eq(6, rows.size(), "HDFC rows, across the page break");
        eq("NEFT CR-MADEUP EMPLOYER LTD-SALARY NOV", rows.get(0).description(), "HDFC wrapped narration is joined, reference dropped");
        eq(false, rows.stream().anyMatch(r -> r.description().contains("@")), "HDFC UPI IDs are dropped");
        eq(-1000000L, rows.get(4).pence(), "HDFC money out, known from the balance");
        refused(() -> HdfcStatement.parse(hdfc.replace("1,000.00 4 2 13,690.50", "1,000.00 4 2 13,690.60")), "summary",
                "HDFC statement whose totals disagree with its summary");
        refused(() -> HdfcStatement.parse(hdfc.replace("10,000.00 37,309.50", "10,000.00 37,309.00")), "does not follow",
                "HDFC statement with a broken running balance");
        refused(() -> HdfcStatement.parse(hdfc.substring(0, hdfc.indexOf("STATEMENT SUMMARY"))), "summary",
                "HDFC statement with no summary");
        rows = CubStatement.parse(cub);
        eq(5, rows.size(), "CUB rows");
        eq(6000000L, rows.get(0).pence(), "CUB money in on the first row");
        eq(-11800L, rows.get(2).pence(), "CUB money out");
        eq(false, rows.stream().anyMatch(r -> r.description().endsWith("12345")), "CUB branch codes are dropped");
        refused(() -> CubStatement.parse(cub.replace("TOTAL 9,933.75", "TOTAL 9,934.75")), "TOTAL",
                "CUB statement whose rows disagree with its TOTAL line");
        refused(() -> CubStatement.parse(cub.replace("118.00 1,07,566.25", "118.00 1,07,567.25")), "does not follow",
                "CUB statement with a broken running balance");
        eq("Income", Categories.categorise(Country.INDIA, "INTEREST PAID TILL 30-NOV-2026", 21200, Map.of()),
                "bank interest paid to you is income");
        eq(100000L, HdfcStatement.read(hdfc).opening(), "HDFC opening balance, from its summary");

        String yearly = Files.readString(Path.of("test/fixtures/hdfc-yearly-statement.txt"));
        eq(true, HdfcYearlyStatement.matches(yearly) && !HdfcStatement.matches(yearly) && !CubStatement.matches(yearly),
                "an HDFC yearly statement is known as that layout only");
        eq(false, HdfcYearlyStatement.matches(hdfc) || HdfcYearlyStatement.matches(cub), "monthly HDFC and CUB are not the yearly layout");
        rows = HdfcYearlyStatement.parse(yearly);
        eq(10, rows.size(), "HDFC yearly rows, across page breaks");
        eq("UPI-SWIGGY LIMITED-UPI", rows.get(0).description(), "HDFC yearly narration above its date is joined to it");
        eq("UPI-MADEUP ELECTRICITY BOARD-ELECTRICITY BILL", rows.get(2).description(),
                "HDFC yearly narration cut mid-word on both sides of its date is joined without spaces");
        eq(true, rows.get(1).description().endsWith("SALARY JAN 2025"), "HDFC yearly narration below its date stays with its row");
        eq("NWD-MADE0001-MADEUP ATM", rows.get(3).description(), "HDFC yearly one-line row takes nothing from its neighbours");
        eq("INTEREST PAID TILL 31-MAR-2025", rows.get(6).description(), "HDFC yearly row with no reference");
        eq(12000000L, rows.get(1).pence(), "HDFC yearly money in, from the deposit column");
        eq(-124050L, rows.get(2).pence(), "HDFC yearly money out, from the withdrawal column");
        eq(2500000L, HdfcYearlyStatement.read(yearly).opening(), "HDFC yearly opening balance, from its summary");
        refused(() -> HdfcYearlyStatement.parse(yearly.replace("25,000.00 7 3 16,155.50", "25,000.00 7 3 16,155.60")), "summary",
                "HDFC yearly statement whose totals disagree with its summary");
        refused(() -> HdfcYearlyStatement.parse(yearly.replace("845.00 0.00 1,32,776.50", "845.00 0.00 1,32,777.50")), "does not follow",
                "HDFC yearly statement with a broken running balance");
        refused(() -> HdfcYearlyStatement.parse(yearly.replace("450.00 0.00 24,550.00", "0.00 450.00 24,550.00")), "does not follow",
                "HDFC yearly statement with a withdrawal in the deposit column");
        refused(() -> HdfcYearlyStatement.parse(yearly.substring(0, yearly.indexOf("STATEMENT SUMMARY"))), "summary",
                "HDFC yearly statement with no summary");
        eq(5000000L, CubStatement.read(cub).opening(), "CUB opening balance, from its first row");
    }

    /** A payment read from two statement layouts, or from the phone and the laptop, is kept once. Made-up rows only. */
    private static void statementRepeats(Path dir) throws Exception {
        Store s = new Store(dir.resolve("repeats-in.db"), Country.INDIA);
        List<Csv.Row> monthly = HdfcStatement.parse(Files.readString(Path.of("test/fixtures/hdfc-statement.txt")));
        eq(6, s.add("HDFC savings", monthly, "statement", ""), "monthly statement");
        // The same payments in the yearly layout, wrapped differently: other descriptions, so other ids.
        List<Csv.Row> yearly = new ArrayList<>();
        for (Csv.Row r : monthly) yearly.add(new Csv.Row(r.date(), r.description().replace("-", " - "), r.pence(), ""));
        yearly.add(new Csv.Row(LocalDate.of(2026, 12, 2), "UPI-MADEUP CAFE", -12000, ""));
        eq(1, s.add("HDFC savings", yearly, "statement", ""), "a yearly statement adds only the payments not imported already");
        eq(0, s.add("HDFC savings", yearly, "statement", ""), "and nothing when imported again");
        eq(7, s.allLines().size(), "each payment held once");

        Csv.Row tea = new Csv.Row(LocalDate.of(2026, 12, 3), "UPI-MADEUP TEA STALL", -2000, "");
        eq(2, s.add("HDFC savings", List.of(tea, tea), "statement", ""), "two equal payments on one day are both kept");
        Csv.Row other = new Csv.Row(LocalDate.of(2026, 12, 3), "UPI-MADEUP TEA - STALL", -2000, "");
        eq(1, s.add("HDFC savings", List.of(other, other, other), "statement", ""), "a third in another layout is added once");
        eq(1, s.add("CUB savings", List.of(tea), "statement", ""), "the same payment in another account is its own");

        // The phone read the same payment from its own statement layout: the laptop keeps its own row.
        Map<String, Object> synced = s.syncWithPhone(List.of(
                Store.map("id", "abcdefabcdefabcdef000001", "date", "2026-12-02", "account", "HDFC savings",
                        "description", "UPI-MADEUP - CAFE", "pence", -12000L, "category", "Eating out", "manual", false, "source", "statement"),
                Store.map("id", "abcdefabcdefabcdef000002", "date", "2026-12-05", "account", "HDFC savings",
                        "description", "UPI-MADEUP BAKERY", "pence", -9000L, "category", "Eating out", "manual", false, "source", "statement"),
                Store.map("id", "abcdefabcdefabcdef000003", "date", "2026-12-02", "account", "HDFC savings",
                        "description", "Cafe again", "pence", -12000L, "category", "Eating out", "manual", true, "source", "manual")),
                Map.of(), Map.of(), List.of());
        eq(2L, ((Number) synced.get("added")).longValue(), "the phone's copy of a payment is not added; a new one and a typed one are");

        eq(Set.of("d"), Store.repeats(Map.of("k", Set.of("a", "b")), List.of("k", "k", "k"), List.of("a", "c", "d")),
                "two held rows, one of them offered again: room for one more of the three");
    }

    /** A database from before a gift card's value was asked, which keeps the older guess for cards without one. */
    private static Store older(Path file) throws java.io.IOException {
        new Store(file);
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file); var insert = c.createStatement()) {
            insert.executeUpdate("INSERT INTO done_once (name) VALUES ('gift-discount')");
        } catch (java.sql.SQLException e) {
            throw new java.io.IOException(e);
        }
        return new Store(file);
    }

    /** What somebody new to the app, with another bank, meets first. */
    private static void newcomer(Path dir) throws Exception {
        Store s = new Store(dir.resolve("newcomer.db"));
        s.opening("Northgate current", LocalDate.of(2026, 10, 1), 32000);
        s.add("Northgate current", List.of(new Csv.Row(LocalDate.of(2026, 11, 28), "SALARY EXAMPLE LTD", 215000, ""),
                new Csv.Row(LocalDate.of(2026, 11, 30), "TO SAVINGS POT", -20000, ""), new Csv.Row(LocalDate.of(2026, 11, 29), "CREDIT CARD PAYMENT", -20000, ""),
                new Csv.Row(LocalDate.of(2026, 11, 27), "AMAZON GIFT CARD", -5000, ""), new Csv.Row(LocalDate.of(2026, 12, 16), "TESCO STORES LEEDS", -3820, "")), "statement", "");
        eq(202000L, s.broughtForward("2026-12"), "a repayment to a card with no statement left the account");
        Map<String, Object> november = s.summary("2026-11"), worth = (Map<String, Object>) november.get("worth");
        eq(-20000L, november.get("unpairedTransfers"), "and is said");
        eq(20000L, worth.get("savings"), "tracked savings are in net worth");
        eq(198180L, worth.get("accounts"), "and the money in the accounts");
        s.setBalance("My bank", "asset", 99900);
        eq("true 0", ((Map<?, ?>) s.summary("2026-11").get("worth")).get("accountsTyped") + " " + ((Map<?, ?>) s.summary("2026-11").get("worth")).get("accounts"), "a bank typed in is not counted twice");
        s.removeBalance("My bank");
        eq(List.of("Northgate current"), s.accountNames(), "its own account names");
        var card = s.giftCards().getFirst();
        eq("5000 true", card.get("face") + " " + card.get("assumed"), "nobody's discount is guessed");
        eq(5000L, new Store(dir.resolve("newcomer.db")).giftCards().getFirst().get("face"), "nor the next time the app starts");
        eq(false, Json.write(s.summary("2026-11").get("giftBack")).contains("SALARY"), "pay is not a friend's money");

        // A till receipt with one figure of its total misread, before and after the bank's payment is known.
        List<Map<String, Object>> items = List.of(Store.map("name", "Madeup milk", "quantity", 1, "pence", 820L), Store.map("name", "Madeup rice", "quantity", 1, "pence", 3000L));
        var late = s.saveBill(new LinkedHashMap<>(Store.map("shop", "Tesco", "date", "2026-12-16", "total", 3829L, "tender", "card", "items", items)));
        eq("saved", late.get("status"), "matched by what its items add up to");
        eq(true, ((String) late.get("note")).contains("£38.20"), "and says so");
        eq(0L, s.payments().toString().split("Awaiting statement", -1).length - 1L, "nothing counted twice");
        s.saveBill(new LinkedHashMap<>(Store.map("shop", "Lidl", "date", "2026-12-20", "total", 3829L, "tender", "card", "items", items)));
        s.add("Northgate current", List.of(new Csv.Row(LocalDate.of(2026, 12, 21), "LIDL GB LEEDS", -3820, "")), "statement", "");
        eq(0L, s.payments().toString().split("Awaiting statement", -1).length - 1L, "a waiting bill finds its payment the same way");
        s.saveBill(new LinkedHashMap<>(Store.map("shop", "Argos", "date", "2026-12-22", "total", 3820L, "tender", "card", "items", items)));
        String waiting = (String) s.linesForPhone().stream().filter(l -> Store.AWAITING.equals(l.get("account"))).findFirst().orElseThrow().get("id");
        s.removeBillPayment(waiting);
        eq(0L, s.payments().toString().split("Awaiting statement", -1).length - 1L, "a payment from a bill can be removed");
        String bank = (String) s.linesForPhone().getFirst().get("id");
        try {
            s.removeBillPayment(bank);
            eq("refused", "removed", "the bank's own payments stay");
        } catch (IllegalArgumentException expected) {
            eq(true, expected.getMessage().contains("statement"), "the bank's own payments stay");
        }
        eq("northgate-2026-10.pdf card [number].pdf 20 26 10 [number]", Store.maskFile("northgate-2026-10.pdf") + " " + Store.maskFile("card 12345678.pdf") + " 20 26 10 "
                + Store.maskFile("87654321"), "a month in a file's name stays, an account number does not");

        // A backup of it all, and back again.
        byte[] file = Backup.seal(Map.of("uk", s.snapshot()), "madeup password");
        eq(false, new String(file, java.nio.charset.StandardCharsets.ISO_8859_1).contains("TESCO"), "locked");
        for (String wrong : List.of("another password", "")) try {
            Backup.open(file, wrong);
            eq("refused", "opened", "a wrong password");
        } catch (IllegalArgumentException expected) {
            eq(true, expected.getMessage().contains("does not open"), "a wrong password");
        }
        for (String weak : List.of("short", "1234567890123", "aaaaaaaaaaaa")) eq(true, Backup.problem(weak) != null, "too weak: " + weak);
        int before = s.linesForPhone().size();
        s.add("Northgate current", List.of(new Csv.Row(LocalDate.of(2026, 12, 29), "MADEUP LATER", -100, "")), "statement", "");
        s.restore(Backup.open(file, "madeup password").get("uk"));
        eq(before, s.linesForPhone().size(), "as it was when backed up");
        eq(true, Files.exists(dir.resolve("newcomer.db.before-restore.bak")), "what was there is kept");
        try {
            s.restore("not a database at all, only some words that go on for long enough to be looked at, and then a few more of them".getBytes());
            eq("refused", "taken", "not a database");
        } catch (IllegalArgumentException expected) {
            eq(before, s.linesForPhone().size(), "nothing changed by a bad file");
        }
    }

    /** Brought forward starts from the money already in an account when its statements begin. */
    private static void openings(Path dir) throws Exception {
        Store s = new Store(dir.resolve("openings-in.db"), Country.INDIA);
        s.add("HDFC savings", HdfcStatement.parse(Files.readString(Path.of("test/fixtures/hdfc-statement.txt"))), "statement", "");
        eq(3652150L, s.broughtForward("2026-12"), "no opening yet: only what came and went");
        s.opening("HDFC savings", LocalDate.of(2026, 11, 1), 100000);
        s.opening("HDFC savings", LocalDate.of(2026, 12, 1), 999999);
        eq(0L, s.broughtForward("2026-10"), "nothing before the first statement");
        eq(100000L, s.broughtForward("2026-11"), "the opening balance is brought into the first month");
        eq(3752150L, s.broughtForward("2026-12"), "the closing balance: a transfer to an account not imported left this one all the same");
        s.mergeOpenings(List.of(Map.of("account", "HDFC savings", "date", "2026-09-01", "pence", 50000),
                Map.of("account", "CUB savings", "date", "bad", "pence", 1), "odd"));
        eq(List.of(Map.of("account", "HDFC savings", "date", "2026-09-01", "pence", 50000L)),
                s.openings(), "an earlier opening from the phone wins; odd ones are skipped");

        // Kinds of statement learned on the phone or here: the newer change wins, and a forgotten one stays forgotten.
        s.saveLayout("examplebank|date,details,amount", "Example savings", true);
        s.mergeLayouts(List.of(Map.of("key", "examplebank|date,details,amount", "account", "Older name", "auto", 1, "changed", "2026-02-01T10:00:00Z"),
                Map.of("key", "otherbank|date,details,amount", "account", "Other current", "auto", 0, "changed", "2026-02-01T10:00:00Z"),
                Map.of("key", "bad", "account", "Bad", "auto", 1, "changed", "soon"), "odd"));
        eq("[Example savings 1, Other current 0]", s.layouts().stream().map(l -> l.get("account") + " " + l.get("auto")).toList().toString(), "layouts from both");
        s.forgetLayout("otherbank|date,details,amount");
        s.mergeLayouts(List.of(Map.of("key", "otherbank|date,details,amount", "account", "Other current", "auto", 0, "changed", "2026-02-01T10:00:00Z")));
        eq(1, s.layouts().size(), "forgotten here, so the phone's older copy does not bring it back");
        eq(2, s.layoutsForPhone().size(), "and the phone is told");
        s.opening("Example savings", LocalDate.of(2026, 11, 1), 5000);
        s.add("Example savings", Csv.parse("05/11/2026,A SHOP,-3.00\n", false));
        s.removeImport(s.lastImport());
        eq(1, s.openings().size(), "an undone import takes its account's starting balance with it");

        // A credit card starts with a debt or nothing; its limit is never money.
        Path file = dir.resolve("card-limit.db");
        Store card = new Store(file);
        card.add("HSBC Rewards credit card", Csv.parse("05/10/2026,TESCO STORES,-300.00\n", false));
        card.add("HSBC debit", Csv.parse("01/10/2026,EMPLOYER SALARY,1000.00\n", false));
        card.mergeOpenings(List.of(Map.of("account", "HSBC Rewards credit card", "date", "2026-10-05", "pence", 600000)));
        eq(List.of(), card.openings(), "a limit sent by the phone is not taken");
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file); var st = c.createStatement()) {
            st.execute("INSERT INTO openings (account, date, pence) VALUES ('HSBC Rewards credit card', '2026-10-05', 600000)");
        }
        eq(70000L, card.broughtForward("2026-11"), "one saved earlier is not counted");
        eq(List.of(), card.openings(), "or sent to the phone");
        card.opening("HSBC Rewards credit card", LocalDate.of(2026, 10, 6), -5000);
        eq(65000L, card.broughtForward("2026-11"), "what was owed takes its place and is taken off");
    }

    private static void refused(java.util.concurrent.Callable<?> read, String says, String what) {
        try {
            read.call();
            eq("refused", "imported", what);
        } catch (Exception e) {
            eq(true, e.getMessage() != null && e.getMessage().startsWith("Statement not imported") && e.getMessage().contains(says),
                    what + " is refused (" + e.getMessage() + ")");
        }
    }

    /** UK and India are separate databases with their own currency and rules. Made-up data only. */
    /** Subscriptions, price rises, stopped payments and bills still to come, from made-up statements. */
    private static void regularPayments(Path dir) throws Exception {
        Store store = new Store(dir.resolve("regular.db"));
        store.add("Monzo", Csv.parse("""
                01/06/2026,SPOTIFY,-11.99
                01/07/2026,SPOTIFY,-11.99
                01/08/2026,SPOTIFY,-11.99
                05/09/2026,NETFLIX,-10.99
                05/10/2026,NETFLIX,-10.99
                05/11/2026,NETFLIX,-12.99
                20/09/2026,MADEUP COUNCIL,-150.00
                20/10/2026,MADEUP COUNCIL,-150.00
                20/11/2026,MADEUP COUNCIL,-150.00
                28/08/2026,MADEUP MOBILE,-25.00
                28/09/2026,MADEUP MOBILE,-25.00
                28/10/2026,MADEUP MOBILE,-25.00
                01/11/2026,MADEUP EMPLOYER,1000.00
                25/11/2026,MADEUP GROCER,-30.00
                """, false));
        Map<String, Object> r = store.regular(LocalDate.of(2026, 11, 26));
        eq("2026-11-25", r.get("importedTo"), "judged from the last imported day");
        Map<String, Map<?, ?>> by = new HashMap<>();
        for (Object o : (List<?>) r.get("payments")) by.put(((String) ((Map<?, ?>) o).get("name")).toUpperCase(Locale.UK), (Map<?, ?>) o);
        eq(Set.of("SPOTIFY", "NETFLIX", "MADEUP COUNCIL", "MADEUP MOBILE"), by.keySet(), "four regular payments");
        eq(true, by.get("NETFLIX").get("rose"), "price rise seen");
        eq(true, by.get("NETFLIX").get("subscription"), "Netflix is a subscription");
        eq(1299L * 12, by.get("NETFLIX").get("yearly"), "yearly cost");
        eq(true, by.get("SPOTIFY").get("stopped"), "Spotify stopped in August");
        eq(false, by.get("MADEUP COUNCIL").get("stopped"), "council tax still running");
        eq(1299L + 15000 + 2500, r.get("monthly"), "monthly total leaves out stopped payments");
        eq(1299L * 12, r.get("subscriptionsYearly"), "only running subscriptions");
        List<?> due = (List<?>) r.get("due");
        eq(1, due.size(), "one bill still to come");
        eq("2026-11-28", ((Map<?, ?>) due.get(0)).get("next"), "the mobile bill on the 28th");
        eq(2500L, r.get("dueTotal"), "total still to come");
        eq((Long) store.savings(LocalDate.of(2026, 11, 26)).get("total") - 2500, r.get("leftAfterBills"), "left over after bills");

        // A month later with nothing new imported: the mobile bill is late, not stopped, and still listed.
        Map<String, Object> later = store.regular(LocalDate.of(2026, 12, 2));
        Map<?, ?> mobile = (Map<?, ?>) ((List<?>) later.get("due")).stream()
                .filter(o -> "MADEUP MOBILE".equalsIgnoreCase((String) ((Map<?, ?>) o).get("name"))).findFirst().orElseThrow();
        eq(false, mobile.get("late"), "after the last import, so not known to be late");
    }

    /** Double charges, payments far above usual, and UK tax years (6 April to 5 April). */
    private static void unusualAndTaxYears(Path dir) throws Exception {
        Store store = new Store(dir.resolve("unusual.db"));
        store.add("Monzo", Csv.parse("""
                01/02/2026,MADEUP CAFE,-4.00
                08/02/2026,MADEUP CAFE,-5.00
                15/02/2026,MADEUP CAFE,-4.50
                01/03/2026,MADEUP CAFE,-60.00
                05/04/2026,MADEUP EMPLOYER,1000.00
                06/04/2026,MADEUP EMPLOYER,2000.00
                10/04/2026,MADEUP SHOP,-25.00
                11/04/2026,MADEUP SHOP,-25.00
                20/04/2026,MADEUP BAKERY,-3.00
                """, false));
        Map<String, Object> u = store.unusual();
        List<?> large = (List<?>) u.get("large");
        eq(1, large.size(), "one payment far above usual");
        eq(6000L, ((Map<?, ?>) large.get(0)).get("pence"), "the 60 pound cafe bill");
        eq(450L, ((Map<?, ?>) large.get(0)).get("usual"), "against the usual 4.50");
        List<?> repeats = (List<?>) u.get("repeats");
        eq(1, repeats.size(), "one possible double charge");
        eq("2026-04-11", ((Map<?, ?>) repeats.get(0)).get("again"), "charged again the next day");

        List<Map<String, Object>> years = store.taxYears();
        eq(List.of("2026-27", "2025-26"), years.stream().map(y -> y.get("year")).toList(), "two UK tax years");
        eq(200000L, years.get(0).get("income"), "6 April starts the new year");
        eq(100000L, years.get(1).get("income"), "5 April ends the old one");
        eq("2026-04-06", years.get(0).get("from"), "UK tax year start");
        eq(5300L, years.get(0).get("spent"), "spending in the new year");
    }

    private static void countries(Path dir) throws Exception {
        eq("£1,234.50", Country.UK.money(123450), "pounds");
        eq("₹1,23,456.78", Country.INDIA.money(12345678), "rupees in lakh grouping");
        eq("₹12,34,56,789.00", Country.INDIA.money(123456789_00L), "rupees in crore grouping");
        eq("₹999.00", Country.INDIA.money(99900), "rupees under a thousand");
        eq("-₹1,500.00", Country.INDIA.money(-150000), "money out in rupees");
        eq(Country.UK, Country.of(null), "no country is the UK");
        eq(Country.INDIA, Country.of(" IN "), "country code ignores case and spaces");
        try {
            Country.of("fr");
            eq("refused", "accepted", "unknown country");
        } catch (IllegalArgumentException e) {
            eq(true, e.getMessage().contains("uk or in"), "unknown country is refused");
        }
        eq(dir.resolve("spend.db"), Country.UK.dataFile(dir.resolve("spend.db")), "UK data stays where it was");
        eq(dir.resolve("spend-in.db"), Country.INDIA.dataFile(dir.resolve("spend.db")), "India data sits beside it");

        indiaStatements();
        statementRepeats(dir);
        openings(dir);
        newcomer(dir);

        // An Indian bank export: account details first, a separator, Dr/Cr and two-digit years, a summary after.
        String export = """
                MADE UP BANK LTD
                Account No :,XXXXXXXX1234
                Statement From :,01/10/26,To :,31/10/26

                Date,Narration,Chq./Ref.No.,Value Dt,Withdrawal Amt.,Deposit Amt.,Closing Balance
                ********,********,********,********,********,********,********
                01/10/26,UPI-SWIGGY-SWIGGY@MADEUP-ORDER,0000123,01/10/26,450.00,,"10,550.00"
                02/10/26,NEFT CR-MADEUP EMPLOYER-SALARY OCT,0000124,02/10/26,,"85,000.00","95,550.00"
                03/10/26,ATW-512345XXXXXX6789-MADEUP ATM,0000125,03/10/26,"2,000.00",,"93,550.00"
                05/10/26,TANGEDCO ELECTRICITY BILL,0000126,05/10/26,"1,240.50",,"92,309.50"

                STATEMENT SUMMARY :-
                Opening Balance,Dr Count,Cr Count,Debits,Credits,Closing Bal
                "11,000.00",3,1,"3,690.50","85,000.00","92,309.50"
                """;
        List<Csv.Row> rows = Csv.parse(export, false);
        eq(4, rows.size(), "Indian export: only the transactions are read");
        eq(LocalDate.of(2026, 10, 1), rows.get(0).date(), "two-digit year");
        eq(-45000L, rows.get(0).pence(), "withdrawal is money out, in paise");
        eq(8500000L, rows.get(1).pence(), "deposit is money in");
        eq(-124050L, Csv.parse("Txn Date\tDescription\tAmount (INR)\n05-10-2026\tX\t1,240.50 Dr\n", false).get(0).pence(),
                "tab separated, with Dr");
        eq(5000L, Csv.parse("Date,Particulars,Amount\n05/10/2026,X,₹50.00 Cr\n", false).get(0).pence(), "rupee sign and Cr");

        eq("Eating out", Categories.categorise(Country.INDIA, "UPI-SWIGGY-ORDER", -1, Map.of()), "Swiggy");
        eq("Groceries", Categories.categorise(Country.INDIA, "UPI-SWIGGY INSTAMART", -1, Map.of()), "Instamart is groceries");
        eq("Electricity", Categories.categorise(Country.INDIA, "TANGEDCO ELECTRICITY BILL", -1, Map.of()), "electricity");
        eq("Cash", Categories.categorise(Country.INDIA, "ATW-[number]-MADEUP ATM", -1, Map.of()), "ATM withdrawal");
        eq("Income", Categories.categorise(Country.INDIA, "NEFT CR-MADEUP EMPLOYER-SALARY OCT", 1, Map.of()), "salary");
        eq("Shopping", Categories.categorise(Country.INDIA, "UPI-FLIPKART", -1, Map.of()), "Flipkart");

        Map<Country, Store> stores = App.openAll(dir.resolve("countries.db"));
        Store uk = stores.get(Country.UK), india = stores.get(Country.INDIA);
        india.add("Made up savings", rows);
        uk.add("Monzo", Csv.parse("01/10/2026,TESCO,-10.00\n", false));
        eq(true, Files.exists(dir.resolve("countries-in.db")), "India has its own file");
        eq(1, uk.allLines().size(), "UK sees only UK payments");
        eq(4, india.allLines().size(), "India sees only Indian payments");
        eq(false, india.categories().contains(Store.SENT_TO_INDIA), "no Sent to India in India");
        eq(true, uk.categories().contains(Store.SENT_TO_INDIA), "UK keeps Sent to India");

        PersonalAgent agent = new PersonalAgent(stores, "t".repeat(40));
        Map<?, ?> inr = agent.answer("spending_total", Map.of("country", "in", "from", "2026-10-01", "to", "2026-10-31"));
        eq("INR", inr.get("currency"), "agent answers India in rupees");
        eq("₹3,690.50", inr.get("total"), "India spending total");
        Map<?, ?> gbp = agent.answer("spending_total", Map.of("from", "2026-10-01", "to", "2026-10-31"));
        eq("GBP", gbp.get("currency"), "agent defaults to the UK");
        eq("£10.00", gbp.get("total"), "UK spending total");
    }
}
