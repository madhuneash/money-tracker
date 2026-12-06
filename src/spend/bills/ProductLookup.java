package spend.bills;

import spend.*;
import spend.money.*;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Looks one product name up in Open Food Facts, a free open database, only when asked. The product
 * name is the only thing sent: no shop, date, price or personal detail.
 */
public final class ProductLookup {
    /** Replaced by tests so they never go online. */
    public interface Fetcher {
        public String get(URI uri) throws IOException;
    }

    public static volatile Fetcher fetcher = ProductLookup::download;

    /** The service allows ten searches a minute. */
    private static final Deque<Long> recent = new ArrayDeque<>();

    public static List<String> search(String name) throws IOException {
        String term = Store.mask(name == null ? "" : name).replace("[number]", "").strip();
        if (term.length() < 3 || term.length() > 80)
            throw new IllegalArgumentException("A product name of 3 to 80 characters is needed.");
        // Only letters, numbers and spaces, so nothing in a name is read as a search command.
        term = term.replaceAll("[^\\p{L}\\p{N}% ]+", " ").replaceAll("\\b(AND|OR|NOT)\\b", " ").replaceAll("\\s+", " ")
                .strip();
        synchronized (recent) {
            long now = System.currentTimeMillis();
            while (!recent.isEmpty() && now - recent.peekFirst() > 60_000) recent.removeFirst();
            if (recent.size() >= 10)
                throw new IllegalArgumentException("Ten checks a minute is the limit. Try again shortly.");
            recent.addLast(now);
        }
        return suggestions(fetcher.get(URI.create("https://search.openfoodfacts.org/search?page_size=24"
                + "&fields=product_name,brands,quantity,countries_tags&q="
                + URLEncoder.encode(term, StandardCharsets.UTF_8))));
    }

    /** Up to eight distinct names, products sold in the UK first. */
    public static List<String> suggestions(String reply) {
        if (!(Json.parse(reply) instanceof Map<?, ?> m) || !(m.get("hits") instanceof List<?> hits))
            throw new IllegalArgumentException("The online service gave an unexpected reply.");
        List<String> uk = new ArrayList<>(), elsewhere = new ArrayList<>();
        for (Object o : hits) {
            if (!(o instanceof Map<?, ?> hit) || !(hit.get("product_name") instanceof String product)
                    || product.isBlank()) continue;
            String brand = first(hit.get("brands")), size = hit.get("quantity") instanceof String q ? q.strip() : "";
            String name = product.strip();
            if (!brand.isEmpty() && !name.toLowerCase(Locale.UK).contains(brand.toLowerCase(Locale.UK)))
                name = brand + " " + name;
            if (!size.isEmpty() && size.length() < 15) name = name + " " + size;
            // This is text from strangers: keep it short and plain.
            name = name.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
            if (name.length() > 60) name = name.substring(0, 60).strip();
            boolean british = hit.get("countries_tags") instanceof List<?> tags && tags.contains("en:united-kingdom");
            (british ? uk : elsewhere).add(name);
        }
        uk.addAll(elsewhere);
        return uk.stream().distinct().limit(8).toList();
    }

    private static String first(Object brands) {
        String brand = brands instanceof List<?> l && !l.isEmpty() ? String.valueOf(l.get(0))
                : brands instanceof String s ? s.split(",")[0] : "";
        return brand.replaceFirst("^[a-z]{2}:", "").strip();
    }

    private static String download(URI uri) throws IOException {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri)
                    .header("User-Agent", "MoneyTracker/1.0 (personal app)")
                    .timeout(Duration.ofSeconds(25)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200)
                throw new IllegalArgumentException("The online service replied with error " + response.statusCode() + ".");
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted.");
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not reach Open Food Facts. Check your internet connection.");
        }
    }
}
