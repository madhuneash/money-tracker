package spend.money;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

/** Finds money that left one of your accounts and arrived in another. */
public final class Transfers {
    private static final int DAYS = 4; // covers a long weekend
    private static final Pattern HINT = Pattern.compile(
            "payment - thank you|transfer|monzo|hsbc|\\btfr\\b|card pymt|credit card|faster payment",
            Pattern.CASE_INSENSITIVE);

    /**
     * A pair needs equal and opposite amounts, two different accounts, dates close together, and
     * wording on at least one side that suggests a transfer. Shop purchases and refunds never pair.
     */
    public static void match(Collection<Store.Txn> all) {
        // First pass: the plain cases. Second: one side is already known to be a transfer (such as a
        // card's "payment - thank you"), so the other side counts even if it was predicted as a bill.
        pass(all, false);
        pass(all, true);
        cardRepayments(all);
    }

    /**
     * A payment out that names one of your own credit cards is a repayment, even before that card's
     * statement is imported: what was bought with the card is counted there. It pairs up as usual once it is.
     */
    private static void cardRepayments(Collection<Store.Txn> all) {
        Map<String, String> cards = new HashMap<>(); // account to the words a bank statement calls it by
        for (Store.Txn t : all)
            if (t.account.toLowerCase(Locale.UK).endsWith(" credit card")) {
                String name = t.account.toLowerCase(Locale.UK).replace(" credit card", "").strip();
                if (name.contains(" ")) cards.put(t.account, name); // one word, such as a bank's name, says too little
            }
        for (Store.Txn t : all)
            if (t.pence < 0 && !t.manual && t.pairedWith == null && t.category.equals(Categories.OTHER) && !t.description.contains("P2P"))
                for (var card : cards.entrySet())
                    if (!card.getKey().equals(t.account) && t.description.toLowerCase(Locale.UK).contains(card.getValue()))
                        t.category = Categories.TRANSFER;
    }

    private static void pass(Collection<Store.Txn> all, boolean oneSideKnown) {
        Map<Long, List<Store.Txn>> arrivals = new HashMap<>();
        for (Store.Txn t : all)
            if (t.pence > 0 && t.pairedWith == null && (oneSideKnown ? changeable(t) : eligible(t, true)))
                arrivals.computeIfAbsent(t.pence, k -> new ArrayList<>()).add(t);

        List<Store.Txn> departures = all.stream()
                .filter(t -> t.pence < 0 && t.pairedWith == null && (oneSideKnown ? changeable(t) : eligible(t, false)))
                .sorted(Comparator.comparing((Store.Txn t) -> t.date).thenComparing(t -> t.id)).toList();

        for (Store.Txn out : departures) {
            Store.Txn best = null;
            long bestGap = DAYS + 1;
            for (Store.Txn in : arrivals.getOrDefault(-out.pence, List.of())) {
                if (in.pairedWith != null || in.account.equals(out.account)) continue;
                if (oneSideKnown
                        ? !out.category.equals(Categories.TRANSFER) && !in.category.equals(Categories.TRANSFER)
                        : !hint(out) && !hint(in)) continue;
                long gap = Math.abs(ChronoUnit.DAYS.between(LocalDate.parse(out.date), LocalDate.parse(in.date)));
                if (gap < bestGap) {
                    best = in;
                    bestGap = gap;
                }
            }
            if (best == null) continue;
            out.pairedWith = best.id;
            best.pairedWith = out.id;
            out.category = Categories.TRANSFER;
            best.category = Categories.TRANSFER;
        }
    }

    private static boolean eligible(Store.Txn t, boolean arriving) {
        if (t.category.equals(Categories.TRANSFER)) return true;
        // A category you chose yourself is never changed.
        if (t.manual) return false;
        return t.category.equals(Categories.OTHER) || (arriving && t.category.equals(Categories.INCOME));
    }

    private static boolean changeable(Store.Txn t) {
        return t.category.equals(Categories.TRANSFER)
                || (!t.manual && !t.category.equals(Store.SENT_TO_INDIA) && !t.category.equals(Store.SAVINGS));
    }

    private static boolean hint(Store.Txn t) {
        return looksLikeTransfer(t.description);
    }

    public static boolean looksLikeTransfer(String description) {
        // Monzo marks payments to other people as P2P; those are not your own money moving.
        // Reward points name the bank but are not your own money moving.
        return !description.contains("P2P") && !description.toLowerCase(Locale.UK).contains("pwr thank you")
                && HINT.matcher(description).find();
    }
}
