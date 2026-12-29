package spend.statements;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Keeps bank statements away from every model. Only the app's own readers handle them, so before a bill is shown to a
 * model its words are checked here, and anything that might be a statement, or has no words to check, stays put.
 */
public final class StatementGuard {
    private static final Pattern SURE = Pattern.compile("(?i)\\b(sort ?code|opening balance|closing balance|balance (brought|carried) forward|"
            + "brought forward|carried forward|statement (of account|period|date|number)|account (statement|summary)|(your|bank|monthly|credit card|current account) statement|"
            + "paid (in|out)\\b.{0,40}\\bbalance|withdrawals?\\b.{0,40}\\bdeposits?|IFSC|minimum payment|credit limit|previous balance|new balance)\\b");
    private static final Pattern HINT = Pattern.compile("(?i)\\b(account (number|no|name)|iban|bic|swift|statement|overdraft|direct debit|standing order|"
            + "faster payment|money (in|out)|interest rate|available balance|bank plc|debit interest)\\b");
    /** A row that starts with a date and ends with an amount, as each payment on a statement does. */
    private static final Pattern PAYMENT_ROW = Pattern.compile("(?i)^\\s*\\d{1,2}[ /.-](\\d{1,2}|[a-z]{3,9})\\b.*\\d[.,]\\d{2}\\s*(cr|dr|d|c)?\\s*$");

    private StatementGuard() {}

    /** The same for a PDF: one the app's own statement readers accept, or all but accept, is a statement whatever its words. */
    public static String refusal(byte[] pdf, String password) throws java.io.IOException {
        try {
            Statements.open(pdf, password, null);
        } catch (AnyStatement.NeedsBalances e) {
            // it is one, but for its balances
        } catch (IllegalArgumentException e) {
            return null;
        }
        return "This looks like a bank statement. Only the app's own reader handles those: import it under Import.";
    }

    /** Why these words may not be shown to a model, or null when they may. */
    public static String refusal(List<String> rows) {
        String text = String.join("\n", rows);
        if (text.chars().filter(Character::isLetter).count() < 12)
            return "Nothing on it could be read, so the app cannot tell it is not a statement.";
        long hints = HINT.matcher(text).results().map(m -> m.group().toLowerCase(java.util.Locale.ROOT)).distinct().count();
        long payments = rows.stream().distinct().filter(r -> PAYMENT_ROW.matcher(r).matches()).count();
        return SURE.matcher(text).find() || hints >= 2 || hints >= 1 && payments >= 3 || payments >= 8
                ? "This looks like a bank statement. Only the app's own reader handles those: import it under Import." : null;
    }
}
