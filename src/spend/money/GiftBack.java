package spend.money;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gift cards passed on to a friend who paid you back. Only suggests: nothing is matched until you say so, and never by
 * a person's name. The phone has the same rules (GiftBack.kt), and both are held to test/fixtures/gift-back.txt.
 */
public final class GiftBack {
    private GiftBack() {}

    public record Card(String id, LocalDate date, long paid) {}

    /** Money received. [free]: what of it is not matched to a card yet. */
    public record In(String id, LocalDate date, long free) {}

    /** A payment is suggested up to this long after the card was bought, and can be chosen for longer. */
    static final int SUGGEST_DAYS = 90, CHOOSE_DAYS = 180;
    /** Several small cards add up to almost any amount, so only dearer ones are suggested together. */
    static final long TOGETHER = 5000;
    static final int MOST_TOGETHER = 5;
    /** A friend may send the price with other shared costs, up to this much more, or three times the price. */
    static final long OTHER_COSTS = 15000;
    private static final java.util.regex.Pattern PAY = java.util.regex.Pattern.compile(
            "(?i)\\b(salary|payroll|wages?|pension|hmrc|dividend|interest)\\b");

    /** Your pay and the like, which no friend sent. */
    public static boolean isPay(String description) {
        return PAY.matcher(description).find();
    }

    /**
     * Card to payment, where the amount is exactly the card's price, or that of two to five cards of one price.
     * The newest cards bought by then are taken: friends pay soon after.
     */
    public static Map<String, String> likely(List<Card> cards, List<In> received) {
        List<Card> open = new ArrayList<>(cards.stream().filter(c -> c.paid() > 0)
                .sorted(Comparator.comparing(Card::date).reversed().thenComparing(Card::id)).toList());
        Map<String, String> found = new LinkedHashMap<>();
        for (In p : received.stream().sorted(Comparator.comparing(In::date).thenComparing(In::id)).toList()) {
            List<Card> fit = open.stream().filter(c -> within(c, p, SUGGEST_DAYS)).toList();
            for (int n = 1; n <= MOST_TOGETHER; n++) {
                if (p.free() <= 0 || p.free() % n != 0) continue;
                long price = p.free() / n;
                if (n > 1 && price < TOGETHER) break;
                List<Card> same = fit.stream().filter(c -> c.paid() == price).limit(n).toList();
                if (same.size() < n) continue;
                for (Card c : same) found.put(c.id(), p.id());
                open.removeAll(same);
                break;
            }
        }
        return found;
    }

    /** What could have paid for this card: at least its price and not far beyond it, received since. The closest amount first. */
    public static List<In> options(Card card, List<In> received) {
        return received.stream().filter(p -> card.paid() > 0 && p.free() >= card.paid()
                        && p.free() <= Math.max(3 * card.paid(), card.paid() + OTHER_COSTS) && within(card, p, CHOOSE_DAYS))
                .sorted(Comparator.comparingLong(In::free).thenComparing(In::date).thenComparing(In::id)).toList();
    }

    private static boolean within(Card c, In p, int days) {
        return !p.date().isBefore(c.date()) && !p.date().isAfter(c.date().plusDays(days));
    }
}
