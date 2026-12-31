package spend.assistant;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Who may call which personal agent tool, with which arguments, decided by the tool server itself. The role comes from
 * the token the caller presented, never from anything the model or a person says, so no prompt can widen it.
 *
 * <ul>
 * <li>ADMIN (the owner's token): every tool, including the budget changes.</li>
 * <li>CLOUD (a cloud model you turned on with your own key): only reads, and not the gift cards. It cannot change a payment, a budget or
 *     anything else, or see a statement: no tool gives those out.</li>
 * <li>GUEST (anyone else): no tools at all. The owner keeps their money to themselves, so there is no guest token;
 *     the role exists so that any caller that is not the owner is refused by rule, not by accident.</li>
 * </ul>
 *
 * Every call's arguments are checked against the tool's own list before anything is read: unknown fields, wrong
 * types, out-of-range numbers, bad or far-off dates and values outside an enum are refused with a fixed message.
 * A few long-standing allowances for small models stay: one word where a list is expected, and whole numbers or
 * yes/no sent as text.
 */
public final class AgentPolicy {
    public enum Role {
        ADMIN, CLOUD, GUEST;

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** A refused call: {@code code} is fixed (permission_denied, invalid_arguments, unknown_tool), the message safe to show. */
    public static final class Denied extends RuntimeException {
        public final String code;

        Denied(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    enum Kind { DATE, MONTH, ENUM, INT, BOOL, TEXT, WORDS, AMOUNT }

    record Arg(Kind kind, List<String> values, long min, long max) {
        static Arg of(Kind kind) {
            return new Arg(kind, List.of(), 0, 0);
        }

        static Arg oneOf(String... values) {
            return new Arg(Kind.ENUM, List.of(values), 0, 0);
        }

        static Arg range(long min, long max) {
            return new Arg(Kind.INT, List.of(), min, max);
        }
    }

    record Tool(Set<Role> roles, Map<String, Arg> args, Set<String> required) {
        boolean allows(Role role) {
            return roles.contains(role);
        }
    }

    public static final int MAX_WORDS = 40, MAX_TEXT = 100;
    /** Dates further back or ahead than this are mistakes, not questions. */
    static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);

    private static final Set<Role> OWNER = EnumSet.of(Role.ADMIN), READER = EnumSet.of(Role.ADMIN, Role.CLOUD);
    private static final Set<String> CHANGES = Set.of("add_budget", "update_budget", "extend_budget", "remove_budget");

    static final Map<String, Tool> TOOLS;

    static {
        Map<String, Arg> filters = new LinkedHashMap<>();
        filters.put("from", Arg.of(Kind.DATE));
        filters.put("to", Arg.of(Kind.DATE));
        filters.put("categories", Arg.of(Kind.WORDS));
        filters.put("exclude_categories", Arg.of(Kind.WORDS));
        filters.put("words", Arg.of(Kind.WORDS));
        filters.put("exclude_words", Arg.of(Kind.WORDS));
        filters.put("accounts", Arg.of(Kind.WORDS));
        filters.put("direction", Arg.oneOf("spent", "received"));

        Map<String, Tool> t = new LinkedHashMap<>();
        t.put("list_categories", new Tool(READER, args(), Set.of()));
        t.put("spending_total", new Tool(READER, args(filters, "group_by",
                Arg.oneOf("none", "category", "merchant", "month", "account")), Set.of()));
        t.put("list_payments", new Tool(READER, args(filters, "limit", Arg.range(1, 50), "sort", Arg.oneOf("largest", "newest")),
                Set.of()));
        t.put("list_bill_items", new Tool(READER, args(Map.of(), "from", Arg.of(Kind.DATE), "to", Arg.of(Kind.DATE),
                "shops", Arg.of(Kind.WORDS), "items", Arg.of(Kind.WORDS), "types", Arg.of(Kind.WORDS), "limit", Arg.range(1, 100)),
                Set.of()));
        t.put("month_summary", new Tool(READER, args(Map.of(), "month", Arg.of(Kind.MONTH)), Set.of("month")));
        t.put("savings", new Tool(READER, args(), Set.of()));
        t.put("regular_payments", new Tool(READER, args(), Set.of()));
        t.put("unusual_payments", new Tool(READER, args(), Set.of()));
        t.put("tax_year_summary", new Tool(READER, args(), Set.of()));
        t.put("trips", new Tool(READER, args(Map.of(), "trip", Arg.of(Kind.TEXT), "kind",
                Arg.oneOf(spend.money.Trips.KINDS.keySet().toArray(String[]::new))), Set.of()));
        // Only the owner's own assistant: a cloud model gets the totals in savings, not each card.
        t.put("gift_cards", new Tool(OWNER, args(Map.of(), "shops", Arg.of(Kind.WORDS), "with_money_left", Arg.of(Kind.BOOL),
                "limit", Arg.range(1, 50)), Set.of()));
        t.put("list_budgets", new Tool(READER, args(), Set.of()));
        t.put("add_budget", new Tool(OWNER, args(Map.of(), "category", Arg.of(Kind.TEXT), "amount", Arg.of(Kind.AMOUNT),
                "recurring", Arg.of(Kind.BOOL), "repeat_words", Arg.of(Kind.TEXT), "start_month", Arg.of(Kind.MONTH)),
                Set.of("category", "amount", "recurring", "repeat_words")));
        t.put("update_budget", new Tool(OWNER, args(Map.of(), "category", Arg.of(Kind.TEXT), "amount", Arg.of(Kind.AMOUNT)),
                Set.of("category", "amount")));
        t.put("extend_budget", new Tool(OWNER, args(Map.of(), "category", Arg.of(Kind.TEXT), "months", Arg.range(1, 24)),
                Set.of("category")));
        t.put("remove_budget", new Tool(OWNER, args(Map.of(), "category", Arg.of(Kind.TEXT)), Set.of("category")));
        TOOLS = Collections.unmodifiableMap(t);
    }

    private static Map<String, Arg> args(Object... pairs) {
        return args(Map.of(), pairs);
    }

    private static Map<String, Arg> args(Map<String, Arg> base, Object... pairs) {
        Map<String, Arg> m = new LinkedHashMap<>(base);
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], (Arg) pairs[i + 1]);
        m.put("country", Arg.oneOf("uk", "in"));
        return Collections.unmodifiableMap(m);
    }

    private AgentPolicy() {
    }

    /** Whether a tool changes anything; every other one only reads. */
    public static boolean changes(String tool) {
        return CHANGES.contains(tool);
    }

    /** The tools a role may see in tools/list. */
    public static boolean visible(String tool, Role role) {
        Tool t = TOOLS.get(tool);
        return t != null && t.allows(role);
    }

    /**
     * Refuses the call unless this role may make it with these arguments. Checks, in order: the tool exists, the role
     * may use it, every argument is known, of the right type and range, and required ones are there.
     */
    public static void check(String name, Map<?, ?> args, Role role) {
        Tool tool = TOOLS.get(name);
        if (tool == null) throw new Denied("unknown_tool", "Unknown tool " + safe(name) + ".");
        if (!tool.allows(role)) throw new Denied("permission_denied", "Permission denied: " + name + " is not available to a " + role.label() + ".");
        for (Object key : args.keySet()) {
            String k = String.valueOf(key);
            Arg spec = tool.args().get(k);
            if (spec == null) throw new Denied("invalid_arguments", "Unexpected argument \"" + safe(k) + "\" for " + name + ".");
        }
        for (String k : tool.required())
            if (args.get(k) == null) throw new Denied("invalid_arguments", k.equals("recurring") || k.equals("repeat_words")
                    ? k + " is needed: " + ASK_REPEAT
                    : k.equals("amount") ? "amount is needed, as a number, e.g. 300." : k + " is needed.");
        for (var e : tool.args().entrySet()) {
            Object v = args.get(e.getKey());
            if (v != null) value(e.getKey(), e.getValue(), v);
        }
        if (args.get("repeat_words") instanceof String words) {
            Boolean said = repeats(words);
            if (said == null || said != Set.of("true", "yes", "y").contains(String.valueOf(args.get("recurring")).strip().toLowerCase(Locale.ROOT)))
                throw bad((said == null ? "Those words don't say whether it repeats: " : "Those words don't match recurring: ") + ASK_REPEAT);
        }
        LocalDate from = date(args.get("from")), to = date(args.get("to"));
        if (from != null && to != null && from.isAfter(to)) throw new Denied("invalid_arguments", "from must not be after to.");
    }

    static final String ASK_REPEAT = "ask the owner whether the budget repeats every month. Nothing was added.";
    private static final Pattern ONCE = Pattern.compile("\\b(once|one[- ]off|single month|one month|(just|only)( for)? (this|next) month|(this|next) month only|for (this|next) month)\\b"
            + "|^\\W*(no|nope|nah)\\b(?! (more|less))|\\b(not|never|no|don['\u2019]?t|doesn['\u2019]?t)( \\w+){0,2} (repeat\\w*|recurring|ongoing|(every|each) (single )?month)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern REPEATS = Pattern.compile("\\b(repeat\\w*|recurring|ongoing|(every|each) (single )?month|all year|(12|twelve) months|every year|month after month)\\b"
            + "|^\\W*(yes|yeah|yep|yup|ok|okay|sure)\\b", Pattern.CASE_INSENSITIVE);

    /**
     * Whether the owner's words say a budget repeats: true, false for one month, or null when they don't say. "£80 a
     * month" doesn't say, as every budget is an amount a month. A model told to ask still sometimes assumes, so the app
     * insists on the words.
     */
    static Boolean repeats(String words) {
        return ONCE.matcher(words).find() ? Boolean.FALSE : REPEATS.matcher(words).find() ? Boolean.TRUE : null;
    }

    private static void value(String key, Arg spec, Object v) {
        switch (spec.kind()) {
            case DATE -> {
                if (!(v instanceof String s) || !s.strip().matches("\\d{4}-\\d{2}-\\d{2}")) throw bad(key + " must be a date, YYYY-MM-DD.");
                LocalDate d;
                try {
                    d = LocalDate.parse(s.strip());
                } catch (DateTimeParseException e) {
                    throw bad(key + " is not a real date.");
                }
                if (d.isBefore(EARLIEST) || d.isAfter(LocalDate.now().plusYears(2)))
                    throw bad(key + " must be between " + EARLIEST + " and two years from today.");
            }
            case MONTH -> {
                if (!(v instanceof String s) || !s.strip().matches("\\d{4}-\\d{2}")) throw bad(key + " must be a month, YYYY-MM.");
                YearMonth m;
                try {
                    m = YearMonth.parse(s.strip());
                } catch (DateTimeParseException e) {
                    throw bad(key + " is not a real month.");
                }
                if (m.isBefore(YearMonth.from(EARLIEST)) || m.isAfter(YearMonth.now().plusYears(2)))
                    throw bad(key + " must be between " + YearMonth.from(EARLIEST) + " and two years from now.");
            }
            case ENUM -> {
                if (!(v instanceof String s) || !spec.values().contains(s.strip().toLowerCase(Locale.ROOT)))
                    throw bad(key + " must be one of: " + String.join(", ", spec.values()) + ".");
            }
            case INT -> {
                long n;
                if (v instanceof Long l) n = l;
                else if (v instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e9) n = d.longValue();
                else if (v instanceof String s && s.strip().matches("-?\\d{1,9}")) n = Long.parseLong(s.strip());
                else throw bad(key + " must be a whole number.");
                if (n < spec.min() || n > spec.max()) throw bad(key + " must be " + spec.min() + " to " + spec.max() + ".");
            }
            case BOOL -> {
                if (!(v instanceof Boolean) && !(v instanceof String s && List.of("true", "false", "yes", "no", "y", "n")
                        .contains(s.strip().toLowerCase(Locale.ROOT)))) throw bad(key + " must be true or false.");
            }
            case TEXT -> {
                if (!(v instanceof String s) || s.isBlank()) throw bad(key + " must be text.");
                if (s.length() > MAX_TEXT) throw bad(key + " is too long (at most " + MAX_TEXT + " characters).");
            }
            case WORDS -> {
                List<?> list = v instanceof String s ? List.of(s) : v instanceof List<?> l ? l : null;
                if (list == null || !list.stream().allMatch(String.class::isInstance)) throw bad(key + " must be a list of words.");
                if (list.size() > MAX_WORDS) throw bad(key + " has too many words (at most " + MAX_WORDS + ").");
                if (list.stream().anyMatch(w -> ((String) w).length() > MAX_TEXT)) throw bad(key + " has a word that is too long.");
            }
            case AMOUNT -> {
                if (!(v instanceof Number) && !(v instanceof String)) throw bad(key + " must be a number, e.g. 300.");
            }
        }
    }

    private static Denied bad(String message) {
        return new Denied("invalid_arguments", message);
    }

    private static LocalDate date(Object v) {
        try {
            return v instanceof String s && !s.isBlank() ? LocalDate.parse(s.strip()) : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** A name from the caller, trimmed to something safe to echo or log. */
    static String safe(String s) {
        String t = s == null ? "" : s.replaceAll("[^A-Za-z0-9_\\-/]", "");
        return t.length() > 40 ? t.substring(0, 40) : t;
    }
}
