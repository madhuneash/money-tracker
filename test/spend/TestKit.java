package spend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Small helpers shared by the test suites. Only made-up data is ever used. */
final class TestKit {
    static {
        // No test may reach a real model, or this computer's own settings and keys: only ones it starts itself.
        try {
            spend.assistant.Models.sendTo(Map.of(spend.assistant.Models.Provider.LOCAL, java.net.URI.create("http://127.0.0.1:9/v1/"),
                    spend.assistant.Models.Provider.ANTHROPIC, java.net.URI.create("http://127.0.0.1:9/v1/"),
                    spend.assistant.Models.Provider.OPENAI, java.net.URI.create("http://127.0.0.1:9/v1/"),
                    spend.assistant.Models.Provider.GEMINI, java.net.URI.create("http://127.0.0.1:9/v1/")));
            App.models = new spend.assistant.Models(tempDir("models"));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private int passed;
    private final List<String> failures = new ArrayList<>();
    private final String suite;

    TestKit(String suite) {
        this.suite = suite;
    }

    void eq(Object expected, Object actual, String what) {
        if (Objects.equals(expected, actual)) passed++;
        else failures.add(what + ": expected <" + expected + "> but was <" + actual + ">");
    }

    void yes(boolean condition, String what) {
        eq(true, condition, what);
    }

    /** Prints the result and gives the exit code: 0 when everything passed. */
    int finish() {
        for (String f : failures) System.out.println("FAIL " + f);
        if (failures.isEmpty()) System.out.println(suite + ": all " + passed + " checks passed.");
        else System.out.println(suite + ": " + failures.size() + " of " + (passed + failures.size()) + " checks failed.");
        return failures.isEmpty() ? 0 : 1;
    }

    static Path tempDir(String name) throws IOException {
        Path dir = Files.createTempDirectory(name);
        dir.toFile().deleteOnExit();
        return dir;
    }

    /** Talks to the dashboard the way its page does. */
    static final class Web {
        final String base;
        final HttpClient http = HttpClient.newHttpClient();
        int status;
        String text;
        HttpResponse<String> last;

        Web(int port) {
            base = "http://localhost:" + port;
        }

        Object get(String path) throws IOException, InterruptedException {
            return send(HttpRequest.newBuilder(URI.create(base + path)).GET());
        }

        Object post(String path, String body) throws IOException, InterruptedException {
            return send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Spend", "1")
                    .POST(HttpRequest.BodyPublishers.ofString(body)));
        }

        Object postBytes(String path, byte[] body) throws IOException, InterruptedException {
            return send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Spend", "1")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
        }

        Object send(HttpRequest.Builder request) throws IOException, InterruptedException {
            HttpResponse<String> r = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            last = r;
            status = r.statusCode();
            text = r.body();
            String type = r.headers().firstValue("Content-Type").orElse("");
            return type.startsWith("application/json") ? Json.parse(text) : text;
        }

        /** A header of the last reply, or "". */
        String header(String name) {
            return last == null ? "" : last.headers().firstValue(name).orElse("");
        }

        /** The error message of the last reply, or "" if it had none. */
        String error() {
            return Json.parse(text) instanceof Map<?, ?> m && m.get("error") instanceof String e ? e : "";
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Object o) {
        return (List<Map<String, Object>>) o;
    }

    /** The first map in the list whose key holds the value. */
    static Map<String, Object> find(Object list, String key, Object value) {
        for (Map<String, Object> m : list(list)) if (Objects.equals(m.get(key), value)) return m;
        return null;
    }
}
