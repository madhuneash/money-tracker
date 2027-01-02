package spend.money;

import spend.*;

import java.time.LocalDate;
import java.util.*;

/** What a question is asking for. Built from the model's reply and checked before use. */
public record Query(LocalDate from, LocalDate to, List<String> categories, List<String> words,
                    List<String> accounts, boolean received, String groupBy) {
    private static final List<String> GROUPS = List.of("none", "category", "merchant", "month", "account");

    public Map<String, Object> view() {
        return Store.map("from", from, "to", to, "categories", categories, "words", words,
                "accounts", accounts, "received", received, "groupBy", groupBy);
    }

    public static Query fromReply(String reply, List<String> known) {
        return fromReply(reply, known, List.of());
    }

    public static Query fromReply(String reply, List<String> known, List<String> knownAccounts) {
        int start = reply.indexOf('{'), end = reply.lastIndexOf('}');
        if (start < 0 || end < start) throw unclear();
        if (!(Json.parse(reply.substring(start, end + 1)) instanceof Map<?, ?> m)) throw unclear();
        if (m.get("unsupported") instanceof String why && !why.isBlank())
            throw new IllegalArgumentException("That can't be answered from your spending data: " + why);
        List<String> categories = list(m.get("categories"));
        List<String> accounts = list(m.get("accounts"));
        String groupBy = m.get("groupBy") instanceof String g ? g : "none";
        // An unknown name would silently widen or empty the answer, so refuse instead.
        if (!known.containsAll(categories) || !knownAccounts.containsAll(accounts) || !GROUPS.contains(groupBy))
            throw unclear();
        return new Query(date(m.get("from")), date(m.get("to")), categories,
                list(m.get("words")).stream().map(w -> w.toLowerCase(Locale.UK).strip())
                        .filter(w -> !w.isEmpty()).toList(),
                accounts, "received".equals(m.get("direction")), groupBy);
    }

    private static LocalDate date(Object o) {
        return o instanceof String s && !s.isBlank() ? LocalDate.parse(s) : null;
    }

    private static List<String> list(Object o) {
        if (o == null) return List.of();
        if (!(o instanceof List<?> l) || !l.stream().allMatch(String.class::isInstance)) throw unclear();
        return l.stream().map(String.class::cast).toList();
    }

    private static IllegalArgumentException unclear() {
        return new IllegalArgumentException("The question was not understood. Try wording it differently.");
    }
}
