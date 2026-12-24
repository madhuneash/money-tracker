package spend.money;

import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Which money received gave back which payment. A payment counts as spending less what was given back of it, in the
 * month it was made, and money given back is not income; what the accounts hold is not touched. A shop's refund is
 * matched by itself, a person's money only by hand. The phone's copy is Refunds.kt; test/fixtures/refunds.txt holds both.
 */
public final class Refunds {
    /** [auto]: may be matched by itself, as money moved between accounts or into savings may not. */
    public record Pay(String id, LocalDate date, long pence, String account, String description, boolean auto) {}

    public record Link(String payment, long pence) {}

    static final int DAYS = 120, CHOOSE_DAYS = 365;

    private static final Pattern PERSON = Pattern.compile("(?i)p2p payment|faster payment|standing order|bank transfer|\\bbacs\\b");
    private static final Pattern NOT_REFUND = Pattern.compile("(?i)thank you|payment received|cashback|\\breward|\\binterest\\b|direct debit payment");
    /** How a card payment ends, or a web address or reference in it: a transfer from a person has none of these. */
    private static final Pattern SHOP = Pattern.compile("(?i)\\w\\.(com|co\\.uk|org|net|io|eu|de|fr|in)\\b|www\\.|\\w\\*|"
            + "(?-i:\\b(GBR|ENG|USA|IRL|DEU|FRA|NLD|BEL|ESP|ITA|LUX|CHE|AUT|PRT|SWE|DNK|NOR|POL|IND)$)");

    private Refunds() {}

    /** A shop's payment, as far as the wording shows: anything bought on a credit card, or a card payment. */
    static boolean isShop(String account, String description) {
        return !PERSON.matcher(description).find() && !NOT_REFUND.matcher(description).find()
                && (account.toLowerCase(Locale.UK).contains("credit card") || SHOP.matcher(description.strip()).find());
    }

    /** A shop's name without the numbers and references that change from one payment to the next. */
    static String key(String description) {
        String text = description.toUpperCase(Locale.UK).replaceAll("\\[[^\\]]*\\]", " ");
        if (text.contains("AMAZON") || text.contains("AMZN")) return "AMAZON";
        StringBuilder out = new StringBuilder();
        for (String w : text.split("[^\\p{L}\\p{N}]+"))
            if (!w.isEmpty() && w.chars().noneMatch(Character::isDigit)) out.append(out.isEmpty() ? "" : " ").append(w);
        return out.toString();
    }

    /**
     * Money received to the payment it gave back, and how much of it. [said]: by hand, refund to payment, or to ""
     * where it is not a refund. A choice about a payment no longer here is left out.
     */
    public static Map<String, Link> links(Collection<Pay> all, Map<String, String> said) {
        Map<String, Pay> byId = new HashMap<>();
        for (Pay p : all) byId.put(p.id(), p);
        Map<String, Long> left = new HashMap<>();
        Map<String, Link> out = new LinkedHashMap<>();
        List<Pay> in = all.stream().filter(p -> p.pence() > 0).sorted(Comparator.comparing(Pay::date).thenComparing(Pay::id)).toList();
        Set<String> settled = new HashSet<>();
        for (Pay r : in) {
            String to = said.get(r.id());
            if (to == null) continue;
            if (to.isEmpty()) { settled.add(r.id()); continue; }
            Pay p = byId.get(to);
            if (p == null || p.pence() >= 0) continue;
            settled.add(r.id());
            long pence = Math.min(r.pence(), left.getOrDefault(to, -p.pence()));
            if (pence > 0) take(out, left, r, p, pence);
        }
        Map<String, List<Pay>> bought = new HashMap<>();
        for (Pay p : all)
            if (p.auto() && p.pence() < 0 && isShop(p.account(), p.description()))
                bought.computeIfAbsent(p.account() + "|" + key(p.description()), k -> new ArrayList<>()).add(p);
        for (List<Pay> l : bought.values()) l.sort(Comparator.comparing(Pay::date).reversed().thenComparing(Pay::id));
        // Everything given back in full is matched before any part of a payment is.
        for (boolean whole : new boolean[] {true, false})
            for (Pay r : in) {
                if (!r.auto() || settled.contains(r.id()) || out.containsKey(r.id()) || !isShop(r.account(), r.description())
                        || key(r.description()).length() < 3) continue;
                for (Pay p : bought.getOrDefault(r.account() + "|" + key(r.description()), List.of())) {
                    if (p.date().isAfter(r.date()) || p.date().isBefore(r.date().minusDays(DAYS))) continue;
                    long rest = left.getOrDefault(p.id(), -p.pence());
                    if (whole ? rest != r.pence() || rest != -p.pence() : rest < r.pence()) continue;
                    take(out, left, r, p, r.pence());
                    break;
                }
            }
        return out;
    }

    private static void take(Map<String, Link> out, Map<String, Long> left, Pay r, Pay p, long pence) {
        out.put(r.id(), new Link(p.id(), pence));
        left.merge(p.id(), -p.pence() - pence, (now, first) -> now - pence);
    }

    /** What could be the other half of [one], to choose from: the same shop first, then the closest amount and day. */
    public static List<Pay> options(Pay one, Collection<Pay> all, Map<String, Link> links) {
        Map<String, Long> back = new HashMap<>();
        for (Link l : links.values()) back.merge(l.payment(), l.pence(), Long::sum);
        String shop = key(one.description());
        return all.stream().filter(p -> {
            if (p.pence() > 0 == one.pence() > 0 || p.pence() == 0) return false;
            Pay paid = one.pence() < 0 ? one : p, in = one.pence() < 0 ? p : one;
            return !links.containsKey(in.id()) && back.getOrDefault(paid.id(), 0L) < -paid.pence()
                    && !paid.date().isAfter(in.date()) && !in.date().isAfter(paid.date().plusDays(CHOOSE_DAYS));
        }).sorted(Comparator.comparing((Pay p) -> !key(p.description()).equals(shop))
                .thenComparing(p -> Math.abs(p.pence() + one.pence()))
                .thenComparing(p -> Math.abs(p.date().toEpochDay() - one.date().toEpochDay())).thenComparing(Pay::id)).toList();
    }
}
