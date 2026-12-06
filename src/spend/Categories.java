package spend;

import java.util.*;
import java.util.regex.Pattern;

/** Keyword rules. The user's own rules are checked before the built-in ones. */
public final class Categories {
    public static final String TRANSFER = "Transfer";
    public static final String INCOME = "Income";
    public static final String OTHER = "Uncategorised";

    public static final List<String> ALL = List.of(
            "Groceries", "Eating out", "Shopping", "Electronics & home", "Transport", "Bills",
            "Subscriptions", "Health", "Entertainment", "Cash", "Fees & interest",
            INCOME, TRANSFER, OTHER);

    private static final Map<String, Pattern> BUILT_IN = new LinkedHashMap<>();

    private static void rule(String category, String words) {
        BUILT_IN.put(category, Pattern.compile("\\b(" + words + ")", Pattern.CASE_INSENSITIVE));
    }

    static {
        // Order matters: "amazon prime" and "uber eats" must win over "amazon" and "uber".
        rule("Sent to India", "remitly|western union|taptap ?send|money2india|remit2india");
        rule(INCOME, "pwr thank you"); // HSBC card reward points paid out
        rule("Gift cards", "voucherstore|perks ?at ?wor"); // statements also cut it to "PERKS AT WOR" // counted when bought: spending the voucher never shows at the bank
        rule(TRANSFER, "payment received|payment - thank you|credit card payment|hsbc card pymt|pot transfer|transfer (to|from)");
        rule("Fees & interest", "interest\\b|late fee|overdraft|non-sterling|annual fee");
        rule("Subscriptions", "netflix|spotify|disney ?\\+|disney plus|amazon prime|prime video|apple\\.com/bill|youtube|icloud|google one|audible|puregym|the gym");
        rule("Eating out", "uber ?\\*? ?eats|deliveroo|just ?eat|mcdonald|kfc\\b|greggs|costa|starbucks|pret\\b|nando|domino|pizza|restaurant|cafe\\b|subway\\b");
        rule("Groceries", "tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|co-?op\\b|m&s food|ocado");
        rule("Electronics & home", "argos|currys|ikea|b&q|screwfix|john lewis");
        rule("Shopping", "amazon|amzn|ebay|primark|next\\b|tk ?maxx|temu|shein");
        rule("Transport", "tfl\\b|trainline|uber\\b|bolt\\b|shell\\b|bp\\b|esso|petrol|parking|national rail|ringgo");
        rule("Bills", "council tax|british gas|octopus|edf\\b|e\\.on|thames water|water\\b|virgin media|sky\\b|bt\\b|vodafone|o2\\b|ee\\b|three\\b|tv licen|insurance|rent\\b|mortgage");
        rule("Health", "boots\\b|superdrug|pharmacy|dentist|optician|specsavers");
        rule("Entertainment", "cinema|odeon|vue\\b|cineworld|steam\\b|playstation|xbox|ticketmaster");
        rule("Cash", "atm\\b|cash withdrawal|cashpoint");
    }

    public static String categorise(String description, long pence, Map<String, String> userRules) {
        String d = description.toLowerCase(Locale.UK);
        // Longest user keyword wins, so a specific rule beats a general one.
        String best = null;
        for (String key : userRules.keySet()) {
            if (d.contains(key) && (best == null || key.length() > best.length())) best = key;
        }
        if (best != null) return userRules.get(best);
        for (var e : BUILT_IN.entrySet()) {
            // Money in from a shop is a refund and stays in the shop's category.
            if (e.getValue().matcher(d).find()) return e.getKey();
        }
        return pence > 0 ? INCOME : OTHER;
    }
}
