package spend.money;

import java.util.*;
import java.util.regex.Pattern;

/** Keyword rules. The user's own rules are checked before the built-in ones. */
public final class Categories {
    public static final String TRANSFER = "Transfer";
    public static final String INCOME = "Income";
    public static final String OTHER = "Uncategorised";
    public static final String BILLS = "Bills";

    /** Subcategories of Bills that every database starts with. More can be added under it. */
    public static List<String> billSubcategories(Country country) {
        List<String> all = new ArrayList<>(List.of("Electricity", "Gas", "Water", "Rent", "Wifi & broadband", "Mobile",
                "Council tax", "Insurance", "TV licence"));
        if (country == Country.INDIA) all.removeAll(List.of("Council tax", "TV licence"));
        return all;
    }

    public static final List<String> ALL = List.of(
            "Groceries", "Eating out", "Shopping", "Electronics & home", "Transport", "Bills",
            "Subscriptions", "Health", "Entertainment", "Travel", "Loans", "Cash", "Fees & interest",
            INCOME, TRANSFER, OTHER);

    private static final Map<String, Pattern> BUILT_IN = new LinkedHashMap<>();
    /** Indian payees and statement wording (UPI, NEFT, ATM codes), for the India database. */
    private static final Map<String, Pattern> INDIA = new LinkedHashMap<>();

    private static void rule(String category, String words) {
        BUILT_IN.put(category, Pattern.compile("\\b(" + words + ")", Pattern.CASE_INSENSITIVE));
    }

    private static void india(String category, String words) {
        INDIA.put(category, Pattern.compile("\\b(" + words + ")", Pattern.CASE_INSENSITIVE));
    }

    static {
        // Order matters: "amazon prime" and "uber eats" must win over "amazon" and "uber".
        rule("Sent to India", "remitly|western union|taptap ?send|money2india|remit2india");
        rule(INCOME, "pwr thank you"); // HSBC card reward points paid out
        rule("Gift cards", "voucherstore|perks ?at ?wor|gift ?cards?\\b|e-?gift|gift voucher"); // statements also cut it to "PERKS AT WOR" // counted when bought: spending the voucher never shows at the bank
        rule("Savings", "(to|from|into) (my |the )?([\\p{L}]+ )?savings\\b|savings (pot|a/?c|account|goal|vault|space)"); // before transfers: "transfer to savings"
        rule(TRANSFER, "payment received|payment - thank you|credit card payment|hsbc card pymt|pot transfer|transfer (to|from)");
        rule("Fees & interest", "interest\\b|late fee|overdraft|non-sterling|annual fee");
        rule("Subscriptions", "netflix|spotify|disney ?\\+|disney plus|amazon prime|prime video|apple\\.com/bill|youtube|icloud|google one|audible|puregym|the gym");
        rule("Travel", "booking\\.com|airbnb|expedia|hotels?\\.com|hotel\\b|hostel|premier inn|travelodge|hilton|marriott|easyjet|ryanair|british airways|jet2|wizz ?air|airlines?\\b|loveholidays|tui\\b|eurostar|eurotunnel"); // before shops and food: "hotel restaurant"
        rule("Eating out", "uber ?\\*? ?eats|deliveroo|just ?eat|mcdonald|kfc\\b|greggs|costa|starbucks|pret\\b|nando|domino|pizza|restaurant|cafe\\b|subway\\b");
        rule("Groceries", "tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|co-?op\\b|m&s food|ocado");
        rule("Electronics & home", "argos|currys|ikea|b&q|screwfix|john lewis");
        rule("Shopping", "amazon|amzn|ebay|primark|next\\b|tk ?maxx|temu|shein");
        rule("Transport", "tfl\\b|trainline|uber\\b|bolt\\b|shell\\b|bp\\b|esso|petrol|parking|national rail|ringgo");
        // Bills, split into its subcategories ([SUBCATEGORIES]); what fits none of them stays in Bills.
        rule("Council tax", "council tax");
        rule("TV licence", "tv licen");
        rule("Electricity", "octopus|edf\\b|e\\.on|ovo\\b|so energy|electric");
        rule("Gas", "british gas|gas\\b");
        rule("Water", "thames water|southern water|anglian water|severn trent|affinity water|water\\b");
        rule("Wifi & broadband", "virgin media|sky\\b|bt\\b|broadband|wi-?fi|fibre|plusnet|talktalk|hyperoptic");
        rule("Mobile", "vodafone|o2\\b|ee\\b|three\\b|giffgaff|lebara|smarty|voxi|lyca");
        rule("Insurance", "insurance|aviva|admiral|direct line");
        rule("Rent", "rent\\b|lettings?\\b");
        rule(BILLS, "mortgage");
        rule("Loans", "student loan|loans?\\b|car finance");
        rule("Health", "boots\\b|superdrug|pharmacy|dentist|optician|specsavers");
        rule("Entertainment", "cinema|odeon|vue\\b|cineworld|steam\\b|playstation|xbox|ticketmaster");
        rule("Cash", "atm\\b|cash withdrawal|cashpoint");

        // Order matters here too: interest paid to you is income, charges are fees.
        india(INCOME, "salary|int\\.? ?pd|credit interest|interest credit|interest paid|cashback");
        india("Gift cards", "gift ?cards?\\b|e-?gift|gift voucher");
        india("Savings", "(to|from|into) (my |the )?([\\p{L}]+ )?savings\\b|savings (pot|a/?c|account|goal|vault|space)");
        india(TRANSFER, "credit card payment|cc payment|card bill pay|self transfer|own account|sweep");
        india("Fees & interest", "charges?\\b|chrg|chgs|annual fee|late fee|penal|interest|gst\\b|sms alert");
        india("Subscriptions", "netflix|hotstar|jiocinema|jio cinema|spotify|prime video|amazon prime|youtube|zee5|sonyliv|google one|icloud");
        india("Eating out", "swiggy(?! ?instamart)|zomato|domino|mcdonald|kfc\\b|starbucks|cafe\\b|restaurant|bakery|pizza|eatfit");
        india("Travel", "makemytrip|goibibo|cleartrip|yatra|oyo\\b|air ?india|indigo|booking\\.com|airbnb|airlines?\\b");
        india("Groceries", "bigbasket|big basket|blinkit|zepto|instamart|dmart|d mart|jiomart|reliance fresh|reliance smart|more retail|spencer|nilgiris|supermarket|kirana");
        india("Electronics & home", "croma|reliance digital|vijay sales|ikea|pepperfry|urban ?company");
        india("Shopping", "amazon|amzn|flipkart|myntra|ajio|meesho|nykaa|tata ?cliq|lifestyle|westside|trends");
        india("Transport", "ola\\b|olacabs|uber|rapido|irctc|redbus|metro|fastag|petrol|fuel|hpcl|bpcl|indian ?oil|iocl|parking");
        india("Electricity", "electricity|eb bill|tneb|tangedco|bescom|msedcl|bses|tata power");
        india("Wifi & broadband", "broadband|fibernet|wi-?fi");
        india("Mobile", "airtel|jio\\b|vodafone|vi prepaid|bsnl|recharge");
        india("Gas", "lpg|indane|bharat gas|hp gas");
        india("Water", "water tax|water bill");
        india("Insurance", "lic\\b|insurance|premium");
        india("Rent", "rent\\b");
        india(BILLS, "property tax|maintenance");
        india("Loans", "emi\\b|loan");
        india("Health", "apollo|pharmeasy|1mg|medplus|netmeds|pharmacy|medical|hospital|clinic|diagnostic|lab\\b");
        india("Entertainment", "bookmyshow|pvr|inox|cinema|steam\\b|playstation");
        india("Cash", "atm\\b|atw-|nwd-|cash wdl|cash withdrawal|cwdr");
    }

    private static final Pattern GIFT_SHOPS = Pattern.compile("voucherstore|perks ?at");

    /** Only a gift card shop's payments are all gift cards. Anyone else's are marked one at a time. */
    public static boolean giftShop(String keyword) {
        return GIFT_SHOPS.matcher(keyword).find();
    }

    public static String categorise(String description, long pence, Map<String, String> userRules) {
        return categorise(Country.UK, description, pence, userRules);
    }

    public static String categorise(Country country, String description, long pence, Map<String, String> userRules) {
        String d = description.toLowerCase(Locale.UK);
        // Longest user keyword wins, so a specific rule beats a general one.
        String best = null;
        for (String key : userRules.keySet()) {
            if (d.contains(key) && (best == null || key.length() > best.length())) best = key;
        }
        if (best != null) return userRules.get(best);
        for (var e : (country == Country.INDIA ? INDIA : BUILT_IN).entrySet()) {
            // Money in from a shop is a refund and stays in the shop's category.
            // A loan paid out to you is not a payment taken off it.
            if (e.getValue().matcher(d).find() && !(pence > 0 && e.getKey().equals("Loans"))) return e.getKey();
        }
        return pence > 0 ? INCOME : OTHER;
    }
}
