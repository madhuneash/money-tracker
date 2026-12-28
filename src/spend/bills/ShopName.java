package spend.bills;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import spend.money.Store;
import spend.statements.AnyStatement;

/** Finds the shop's own name on a bill, whether or not it is one this program knows (ShopName.kt on the phone). */
final class ShopName {
    private ShopName() {}

    private static final Pattern THANKS = Pattern.compile(
            "(?i)\\bthank(?:s| you) for (?:(?:shopping|ordering|buying|your \\w+) (?:at|with|from|to)|visiting) (.{2,60}?)\\s*(?:[!,|]|\\.(?!\\w)|$)");
    /** Said of another company, which is not the shop: "brought to you by", "a concession in". */
    private static final Pattern ABOUT_ANOTHER = Pattern.compile(
            "(?i)\\b(brought to|exclusively by|operated by|on behalf of|in partnership|part of the|concession|franchise|powered by)\\b");
    /** What follows the name at the top of a bill: a phone number, a date, a till's details. */
    private static final Pattern DETAIL = Pattern.compile("(?i)\\b(tel|telephone|phone|vat|date|till|cashier|operator|store (no|number)|receipt (no|number))\\b"
            + "|\\b\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}\\b|\\b\\d{1,2} (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w* \\d{2,4}\\b"
            + "|\\b[a-z]{1,2}\\d[a-z\\d]? ?\\d[a-z]{2}\\b|\\b0\\d{2,4} ?\\d{3,4} ?\\d{3,4}\\b");
    private static final Pattern NOT_A_NAME = Pattern.compile("(?i)\\b(receipt|e-?receipt|invoice|orders?|bill|statement|copy|welcome|hello|hi|dear|your|you|we|our|us"
            + "|thanks?|summary|details|payment|paid|purchased?|basket|trolley|checkout|deliver\\w*|confirmation|page|menu|search|account|total|items?|qty|price"
            + "|every little helps|live well for less|card|visa|mastercard|sold|collect\\w*)\\b|[:@/£$|]");
    private static final Pattern PRICED = Pattern.compile("\\d[.,]\\s?\\d{2}\\b");
    private static final Pattern LETTER = Pattern.compile("(?i)\\b(invoice|bill(ing|ed)? (to|address)|dear)\\b");

    /** The shop a till receipt or e-mailed receipt is from, or "". */
    static String of(List<String> rows) {
        String thanked = thanked(rows);
        if (!thanked.isEmpty()) return thanked;
        List<String> own = own(rows);
        List<String> top = own.stream().filter(r -> !Bill.PHONE_BAR.matcher(r).find()).limit(3).filter(r -> !PRICED.matcher(r).find()).toList();
        String known = known(String.join("\n", top));
        if (!known.isEmpty()) return known;
        String site = AnyStatement.site(String.join("\n", own));
        known = known(site);
        if (!known.isEmpty()) return known;
        String heading = heading(rows);
        if (!heading.isEmpty()) return heading;
        known = known(String.join("\n", own));
        return !known.isEmpty() ? known : titled(site);
    }

    static String known(String text) {
        return (String) Screenshot.details(text).get("shop");
    }

    static String titled(String site) {
        return site.isEmpty() ? "" : Character.toUpperCase(site.charAt(0)) + site.substring(1);
    }

    /** "Thank you for shopping at ...". */
    static String thanked(List<String> rows) {
        for (String row : rows) {
            Matcher m = THANKS.matcher(row);
            if (!m.find()) continue;
            String name = m.group(1).replaceAll("(?i)\\s+(today|online|again|and we|we|on|in store)\\b.*$", "").strip();
            if (name.matches("(?i)(us|our|your|this|the (app|store|shop))\\b.*") || letters(name) < 2) continue;
            String known = known(name);
            if (!known.isEmpty()) return known;
            String site = AnyStatement.site(name); // "at www.exampleshop.co.uk"
            return !site.isEmpty() && name.matches("(?i)(https?://)?(www\\.)?" + Pattern.quote(site) + "\\..*") ? titled(site) : tidy(name);
        }
        return "";
    }

    /** The rows that are not about another company; such a sentence may run on for some rows. */
    static List<String> own(List<String> rows) {
        List<String> out = new ArrayList<>();
        int until = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (ABOUT_ANOTHER.matcher(rows.get(i)).find()) {
                until = i + 5;
                // Its first words may be on the row above: "Shop A is" / "brought to you by B".
                if (!out.isEmpty() && i > 3) out.removeLast();
            }
            if (i > until) out.add(rows.get(i));
        }
        return out;
    }

    /** A letter or invoice begins with whose it is, not always the shop. */
    static boolean letter(List<String> rows) {
        return rows.stream().anyMatch(r -> LETTER.matcher(r).find());
    }

    /** The first words on the paper, when the shop's phone number, address or the date come soon after. */
    static String heading(List<String> rows) {
        List<String> top = rows.stream().filter(r -> !Bill.PHONE_BAR.matcher(r).find() && letters(r) + digits(r) >= 2).limit(8).toList();
        int at = 0;
        while (at < top.size() && at < 2 && letters(top.get(at)) < 3 && digits(top.get(at)) == 0) at++;
        if (at >= top.size()) return "";
        String name = top.get(at).strip();
        // A name on two rows: "Salt &" / "Pepper Stores".
        if (name.matches("(?i).*(&|\\band)$") && at + 1 < top.size()) name += " " + top.get(++at).strip();
        if (letters(name) < 3 || digits(name) > 2 || name.length() > 40 || name.split("\\s+").length > 6
                || NOT_A_NAME.matcher(name).find() || DETAIL.matcher(name).find()) return "";
        for (int i = at + 1; i < top.size() && i <= at + 5; i++) {
            if (DETAIL.matcher(top.get(i)).find()) return tidy(name);
            if (PRICED.matcher(top.get(i)).find()) return "";
        }
        return "";
    }

    private static String tidy(String name) {
        String s = Store.mask(name.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N})!]+$", "")).strip();
        // In a logo's letters a last "s" looks like a capital: "StoreS".
        s = Pattern.compile("(?<=\\p{Ll}{2})S\\b").matcher(s).replaceAll("s");
        return s.length() > 40 ? s.substring(0, 40).strip() : s;
    }

    private static long letters(String s) {
        return s.chars().filter(Character::isLetter).count();
    }

    private static long digits(String s) {
        return s.chars().filter(Character::isDigit).count();
    }
}
