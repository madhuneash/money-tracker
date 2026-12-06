package spend.statements;

import spend.*;

import java.util.*;

/** Prints the layout of a JSON or CSV file (names and types), never the values. */
public final class Describe {
    public static String of(String text) {
        if (text.startsWith("﻿")) text = text.substring(1);
        String start = text.stripLeading();
        if (start.startsWith("{") || start.startsWith("[")) {
            Set<String> paths = new LinkedHashSet<>();
            walk(Json.parse(text), "$", paths);
            return String.join("\n", paths);
        }
        List<List<String>> rows = Csv.records(text);
        if (rows.isEmpty()) return "Empty file";
        List<String> first = rows.get(0);
        // A first line containing dates or amounts is data, not a header, so it is not shown.
        boolean data = first.stream().anyMatch(c -> Csv.date(c) != null || c.trim().matches("-?[\\d,]+\\.\\d\\d"));
        return data
                ? "CSV without a header row: " + first.size() + " columns, " + rows.size() + " rows"
                : "CSV columns: " + String.join(" | ", first) + "\nRows: " + (rows.size() - 1);
    }

    private static void walk(Object v, String path, Set<String> out) {
        if (v instanceof Map<?, ?> m) {
            for (var e : m.entrySet()) {
                // Keys that look like identifiers or dates could be personal, so they are hidden.
                String key = String.valueOf(e.getKey());
                walk(e.getValue(), path + "." + (key.matches(".*(\\d{3}|@).*") ? "<key>" : key), out);
            }
        } else if (v instanceof List<?> l) {
            for (Object o : l) walk(o, path + "[]", out);
        } else {
            String type = v == null ? "empty" : v instanceof Number ? "number"
                    : v instanceof Boolean ? "true/false" : "text";
            out.add(path + " : " + type);
        }
    }
}
