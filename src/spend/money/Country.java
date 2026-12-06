package spend.money;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Each country's money is kept in its own database, so totals, budgets and categories never mix
 * currencies. Amounts are whole units of the currency's smallest coin (pence, paise).
 */
public enum Country {
    UK("uk", "UK", "GBP", "£", ""),
    INDIA("in", "India", "INR", "₹", "-in");

    public final String code, label, currency, symbol;
    private final String fileSuffix;

    Country(String code, String label, String currency, String symbol, String fileSuffix) {
        this.code = code;
        this.label = label;
        this.currency = currency;
        this.symbol = symbol;
        this.fileSuffix = fileSuffix;
    }

    /** The country a request names; none means the UK, as before countries existed. */
    public static Country of(String code) {
        if (code == null || code.isBlank()) return UK;
        for (Country c : values())
            if (c.code.equalsIgnoreCase(code.strip())) return c;
        throw new IllegalArgumentException("Unknown country \"" + code + "\". Use uk or in.");
    }

    /** UK data stays in the file it always used; another country's sits beside it (spend-in.db). */
    public Path dataFile(Path ukFile) {
        if (fileSuffix.isEmpty()) return ukFile;
        String name = ukFile.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        return ukFile.resolveSibling(stem + fileSuffix + ext);
    }

    /** An amount the way people in the country write it: £1,234.50 or ₹1,23,456.50. */
    public String money(long minor) {
        if (this != INDIA) return String.format(Locale.UK, symbol + "%,.2f", minor / 100.0);
        String sign = minor < 0 ? "-" : "";
        long abs = Math.abs(minor), whole = abs / 100;
        String digits = Long.toString(whole);
        StringBuilder grouped = new StringBuilder();
        // The last three digits form one group; the rest are grouped in twos (lakh, crore).
        int head = digits.length() - 3;
        if (head <= 0) grouped.append(digits);
        else {
            String front = digits.substring(0, head);
            for (int i = 0; i < front.length(); i++) {
                if (i > 0 && (front.length() - i) % 2 == 0) grouped.append(',');
                grouped.append(front.charAt(i));
            }
            grouped.append(',').append(digits.substring(head));
        }
        return sign + symbol + grouped + String.format(Locale.ROOT, ".%02d", abs % 100);
    }
}
