package spend.bills;

import java.util.*;

/**
 * Rough food types for bill items, from words in the product name: protein (meat, fish, eggs), greens,
 * vegetables, fruit, dairy, drinks, grains, bakery, snacks and household. An item can have more than one
 * (milk is dairy and a drink; greens are vegetables too). No amounts or nutrients: only what kind of thing
 * was bought. Anything not recognised has no type and shows as "other"; the owner can set an item's types.
 */
public final class FoodTypes {
    private FoodTypes() {}

    /** Every type, in the order they are shown. */
    public static final List<String> ALL = List.of("protein", "greens", "vegetables", "fruit", "dairy", "drinks", "grains",
            "bakery", "snacks", "household");

    public static final Map<String, String> LABELS = Map.of("protein", "Protein", "greens", "Greens",
            "vegetables", "Vegetables", "fruit", "Fruit", "dairy", "Dairy", "drinks", "Drinks", "grains", "Grains",
            "bakery", "Bakery", "snacks", "Snacks and sweets", "household", "Household");

    private static final Map<String, Set<String>> WORDS = new HashMap<>();
    /** Phrases read before single words; their words are then not read again. */
    private static final Map<String, Set<String>> PHRASES = new LinkedHashMap<>();

    private static void words(String types, String list) {
        Set<String> t = Set.of(types.split(" "));
        for (String w : list.trim().split("\\s+")) WORDS.merge(Purchases.single(w), t, FoodTypes::union);
    }

    private static void phrase(String types, String... phrases) {
        Set<String> t = types.isEmpty() ? Set.of() : Set.of(types.split(" "));
        for (String p : phrases) PHRASES.put(p, t);
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    static {
        words("protein", """
                meat chicken chkn beef lamb mutton goat pork turkey duck ham bacon sausage mince steak burger meatball
                chorizo salami pepperoni gammon liver kebab drumstick thigh breast wing fillet keema
                fish salmon tuna cod haddock mackerel sardine prawn shrimp crab pollock basa trout kipper anchovy
                seabass hake tilapia pomfret egg""");
        words("greens vegetables", """
                spinach lettuce kale cabbage rocket chard iceberg romaine
                coriander methi fenugreek palak parsley dill watercress""");
        words("vegetables", """
                vegetable veg onion tomato potato carrot pepper chilli cucumber cauliflower broccoli mushroom courgette
                zucchini aubergine brinjal pea sweetcorn corn leek celery garlic ginger beetroot parsnip swede turnip
                radish squash pumpkin okra bhindi asparagus sprout bean chickpea edamame yam cassava gourd shallot
                salad""");
        words("fruit", """
                fruit apple banana orange lemon lime grape pear plum peach nectarine mango melon watermelon pineapple
                avocado berry strawberry raspberry blueberry blackberry cherry kiwi date fig coconut pomegranate papaya
                guava clementine satsuma mandarin apricot grapefruit lychee raisin sultana""");
        words("dairy", """
                cheese cheddar mozzarella paneer yoghurt yogurt butter cream ghee curd dahi kefir quark skyr halloumi
                feta parmesan brie ricotta mascarpone fraiche custard tofu""");
        words("dairy drinks", "milk lassi buttermilk milkshake");
        words("drinks", """
                juice water squash cola coke lemonade soda tea teabag coffee smoothie drink beer wine cider lager ale
                vodka gin whisky whiskey rum brandy prosecco kombucha tonic cordial""");
        words("grains", """
                rice basmati flour atta maida pasta spaghetti penne fusilli macaroni noodle oat porridge cereal muesli
                granola cornflake weetabix couscous quinoa semolina sooji rava poha lentil dal dhal daal toor moong
                masoor urad barley bulgur millet ragi""");
        words("bakery grains", "bread loaf baguette bagel pitta naan roti chapati paratha wrap tortilla");
        words("bakery", "roll croissant bun muffin crumpet pastry doughnut donut brioche scone teacake");
        words("bakery snacks", "cake");
        words("snacks", """
                chocolate choc crisp biscuit cookie candy popcorn cracker flapjack haribo pringle nacho dessert
                jelly toffee fudge marshmallow wafer""");
        words("household", """
                detergent laundry softener soap handwash shampoo conditioner toothpaste toothbrush tissue foil bleach
                cleaner nappy nappies wipe deodorant razor battery dishwasher shower lotion moisturiser sanitiser bodywash""");

        // Phrases that a word alone would get wrong. Each also matches with a final s ("baked beans").
        phrase("dairy snacks", "ice cream", "ice lolly");
        phrase("snacks", "milk chocolate", "cream cracker", "jelly bean", "corn chip", "tortilla chip", "sweets",
                "easter egg");
        phrase("drinks", "ginger beer", "ginger ale", "coconut water", "green tea", "oat milk", "oat drink",
                "almond milk", "soya milk", "soy milk", "coconut milk");
        phrase("grains", "corn flake", "rice cake", "egg noodle");
        phrase("vegetables", "baked bean", "sweet potato", "spring onion", "green bean");
        phrase("greens vegetables", "spring greens", "mixed greens", "curry leaves", "pak choi", "bok choy",
                "salad leaves", "baby leaf", "mixed leaf", "salad leaf");
        phrase("", "black pepper", "peanut butter", "salad cream", "tomato ketchup", "tomato sauce", "chilli sauce",
                "sweet chilli");
        phrase("household", "washing up", "washing powder", "kitchen roll", "toilet roll", "cling film", "bin bag",
                "light bulb");
    }

    /** Words that make a product only a snack: "chicken crisps" and "cheese biscuits" are not protein or dairy. */
    private static final Set<String> SNACK_ONLY = Set.of("crisp", "biscuit", "cookie", "candy", "popcorn",
            "cracker", "haribo", "pringle", "nacho", "chocolate", "choc", "wafer", "toffee", "fudge", "marshmallow");
    /** Words that make the meat or fish in a name only a flavour. */
    private static final Set<String> FLAVOUR = Set.of("flavour", "flavor", "stock", "gravy", "seasoning", "cube");

    /** The types a product name suggests, in display order; empty when nothing is recognised. */
    public static List<String> of(String name) {
        String text = " " + Purchases.plain(Purchases.tidy(name == null ? "" : name)) + " ";
        List<String> words = new ArrayList<>();
        for (String w : text.trim().split(" ")) if (!w.isEmpty()) words.add(Purchases.single(w));
        Set<String> found = new HashSet<>();
        Set<String> used = new HashSet<>(); // words already read as part of a phrase
        for (var p : PHRASES.entrySet())
            if (text.contains(" " + p.getKey() + " ") || text.contains(" " + p.getKey() + "s ")) {
                found.addAll(p.getValue());
                for (String w : p.getKey().split(" ")) used.add(Purchases.single(w));
            }
        Set<String> fromWords = new HashSet<>();
        for (String w : words) {
            if (used.contains(w)) continue;
            // "peaches" and "radishes": single() keeps the e
            Set<String> t = WORDS.getOrDefault(w, w.endsWith("he") ? WORDS.get(w.substring(0, w.length() - 1)) : null);
            if (t != null) fromWords.addAll(t);
        }
        if (words.stream().anyMatch(FLAVOUR::contains)) fromWords.remove("protein");
        boolean household = found.contains("household") || fromWords.contains("household");
        if (household) return List.of("household");
        if (words.stream().anyMatch(w -> !used.contains(w) && SNACK_ONLY.contains(w))) {
            // chocolate yoghurt and a chocolate milkshake stay dairy; cheese and onion crisps do not
            boolean keepDairy = words.stream().anyMatch(w -> Set.of("yoghurt", "yogurt", "milkshake").contains(w));
            boolean keepDrink = words.stream().anyMatch(w -> Set.of("milkshake", "drink").contains(w));
            fromWords.retainAll(Set.of("snacks", "bakery", "grains", "dairy", "drinks"));
            if (!keepDairy) fromWords.remove("dairy");
            if (!keepDrink) fromWords.remove("drinks");
            fromWords.add("snacks");
        }
        found.addAll(fromWords);
        if (found.contains("greens")) found.add("vegetables");
        return ALL.stream().filter(found::contains).toList();
    }

    /** Types as given by the owner or an agent: known ones only, in display order. */
    public static List<String> clean(Collection<String> types) {
        Set<String> wanted = new HashSet<>();
        for (String t : types) {
            String k = t == null ? "" : t.strip().toLowerCase(Locale.UK);
            if (k.equals("other") || k.isEmpty()) continue;
            if (!ALL.contains(k)) throw new IllegalArgumentException("Unknown food type: " + t + ". Use " + String.join(", ", ALL) + ".");
            wanted.add(k);
        }
        return ALL.stream().filter(wanted::contains).toList();
    }
}
