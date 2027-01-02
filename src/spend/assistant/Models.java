package spend.assistant;

import spend.*;
import spend.money.Store;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * The model that reads a bill the app's own reader could not, and answers questions: the one on this computer, or,
 * only when you turn it on and give your own key, one of three cloud services. The services' addresses are fixed
 * here, so a changed setting can never send anything elsewhere, and a redirect is not followed.
 *
 * <p>Statements never come here, only the outline of one the app cannot make out, with every letter and digit hidden. Callers pass bills through {@link spend.statements.StatementGuard} first, and what
 * a cloud model may look up is decided by {@link AgentPolicy.Role#CLOUD}.
 */
public final class Models {
    public enum Provider {
        LOCAL("On this computer", "http://127.0.0.1:8000/v1/"),
        ANTHROPIC("Anthropic (Claude)", "https://api.anthropic.com/v1/"),
        OPENAI("OpenAI", "https://api.openai.com/v1/"),
        GEMINI("Google (Gemini)", "https://generativelanguage.googleapis.com/v1beta/openai/");

        public final String label;
        final String address;

        Provider(String label, String address) {
            this.label = label;
            this.address = address;
        }

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Provider of(Object code) {
            for (Provider p : values()) if (p.code().equals(code)) return p;
            throw new IllegalArgumentException("Choose one of the listed models.");
        }
    }

    /** [bills]: may read a misread bill. [questions]: may look things up to answer you, and change budgets when asked. [layouts]: may see the hidden outline of a new kind of statement. */
    public record Choice(Provider provider, String model, boolean bills, boolean questions, boolean layouts) {
        public static final Choice LOCAL = new Choice(Provider.LOCAL, "", true, true, true);

        public boolean cloud() {
            return provider != Provider.LOCAL;
        }
    }

    /** A tool the model asked to use. */
    public record Call(String id, String name, Map<?, ?> arguments) {}

    /** One reply: words, the tools it wants, and the message to send back unchanged on the next turn. */
    public record Turn(String text, List<Call> calls, Map<?, ?> message, long tokensIn, long tokensOut) {}

    private static volatile Map<Provider, URI> elsewhere = Map.of();

    /** For tests, so that none of them reaches a real service: only addresses on this computer are taken. */
    public static void sendTo(Map<Provider, URI> addresses) {
        for (URI u : addresses.values())
            if (!"127.0.0.1".equals(u.getHost())) throw new IllegalArgumentException("Only this computer.");
        elsewhere = Map.copyOf(addresses);
    }

    private final Path dir;

    public Models(Path dataDir) {
        dir = dataDir;
    }

    /** Kept for this run when there is no agent token to key the log with. */
    private static final String RUN = UUID.randomUUID().toString();

    /** The same log as a personal agent's calls, so what a cloud model looked up can be checked afterwards. */
    public AuditLog audit() throws IOException {
        String token = PersonalAgent.token(dir);
        return new AuditLog(AuditLog.in(dir), token == null ? RUN : token);
    }

    // ------------------------------------------------------------------ your choice, and the key

    private Path choiceFile() {
        return dir.resolve("model-choice.json");
    }

    private Path keyFile(Provider p) {
        return dir.resolve("cloud-" + p.code() + "-key.txt");
    }

    public Choice choice() {
        try {
            if (Files.exists(choiceFile()) && Json.parse(Files.readString(choiceFile())) instanceof Map<?, ?> m) {
                Provider p = Provider.of(m.get("provider"));
                if (p == Provider.LOCAL) return new Choice(p, "", !Boolean.FALSE.equals(m.get("bills")), true, true);
                if (Files.exists(keyFile(p)) && m.get("model") instanceof String model && !model.isBlank())
                    return new Choice(p, model, Boolean.TRUE.equals(m.get("bills")), Boolean.TRUE.equals(m.get("questions")), Boolean.TRUE.equals(m.get("layouts")));
            }
        } catch (IOException | RuntimeException e) {
            // An unreadable choice must never turn a cloud model on.
        }
        return Choice.LOCAL;
    }

    /** What the settings box shows. The key itself is never given back, only whether there is one. */
    public Map<String, Object> view() {
        Choice c = choice();
        return Store.map("use", used(java.time.YearMonth.now()), "provider", c.provider().code(), "model", c.model(), "bills", c.bills(), "questions", c.questions(), "layouts", c.layouts(),
                "providers", Arrays.stream(Provider.values()).map(p -> Store.map("code", p.code(), "label", p.label,
                        "hasKey", p != Provider.LOCAL && Files.exists(keyFile(p)))).toList());
    }

    public synchronized void choose(Map<?, ?> m) throws IOException {
        Provider p = Provider.of(m.get("provider"));
        String model = m.get("model") instanceof String s ? s.strip() : "";
        if (p != Provider.LOCAL) {
            if (!Files.exists(keyFile(p))) throw new IllegalArgumentException("Save your " + p.label + " key first.");
            if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{1,99}")) throw new IllegalArgumentException("Choose a model.");
        }
        write(choiceFile(), Json.write(Store.map("provider", p.code(), "model", model,
                "bills", Boolean.TRUE.equals(m.get("bills")), "questions", Boolean.TRUE.equals(m.get("questions")), "layouts", Boolean.TRUE.equals(m.get("layouts")))));
    }

    /** Keeps a key after the service has accepted it, and returns the models it may use. */
    public List<String> saveKey(String provider, String key) throws IOException {
        Provider p = Provider.of(provider);
        String clean = key.strip();
        if (p == Provider.LOCAL || !clean.matches("[\\x21-\\x7e]{16,300}")) throw new IllegalArgumentException("That does not look like a key.");
        List<String> models = list(p, clean);
        Secrets.writeSecret(keyFile(p), clean); // encrypted at rest with DPAPI where available
        return models;
    }

    /** Deletes the key, and goes back to this computer's model if it was in use. */
    public synchronized void forgetKey(String provider) throws IOException {
        Provider p = Provider.of(provider);
        boolean used = choice().provider() == p;
        Files.deleteIfExists(keyFile(p));
        if (used) Files.deleteIfExists(choiceFile());
    }

    public List<String> models(String provider) throws IOException {
        Provider p = Provider.of(provider);
        return p == Provider.LOCAL ? List.of() : list(p, key(p));
    }

    private void write(Path file, String text) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(file, text);
        try {
            Files.setPosixFilePermissions(file, Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException e) {
            // Windows: the folder's own permissions keep other accounts out.
        }
    }

    private String key(Provider p) throws IOException {
        if (p == Provider.LOCAL) {
            Path file = Settings.path("llm.keyfile", "data/llm-key.txt");
            return Files.exists(file) ? Files.readString(file).replace("\uFEFF", "").strip() : "";
        }
        String k = Secrets.readSecret(keyFile(p)); // unwraps the DPAPI-encrypted cloud key; cached by modification time
        return k == null ? "" : k;
    }

    private List<String> list(Provider p, String key) throws IOException {
        Object reply = send(p, key, "models" + (p == Provider.ANTHROPIC ? "?limit=100" : ""), null, 20);
        List<String> out = new ArrayList<>();
        if (reply instanceof Map<?, ?> m && m.get("data") instanceof List<?> data)
            for (Object o : data)
                if (o instanceof Map<?, ?> one && one.get("id") instanceof String id) out.add(id.startsWith("models/") ? id.substring(7) : id);
        if (out.isEmpty()) throw new IllegalArgumentException(p.label + " listed no models for this key.");
        return out;
    }

    // ------------------------------------------------------------------ asking

    /** One question with no tools, for the filters and tips. */
    public String ask(String prompt) throws IOException {
        Choice c = choice();
        if (!c.cloud()) return Assistant.run(prompt);
        if (!c.questions()) throw new IllegalArgumentException("Questions are turned off for the cloud model. Turn them on in Settings.");
        return turn(c, "Reply with JSON only.", List.of(Map.of("role", "user", "content", prompt)), List.of()).text();
    }

    /** The filled-in form for some pictures. [form] is a JSON schema that every one of the services accepts. */
    public Object fill(Choice c, String system, String request, List<byte[]> jpegs, Map<String, Object> form) throws IOException {
        List<Object> parts = new ArrayList<>();
        for (byte[] jpeg : jpegs) {
            String data = Base64.getEncoder().encodeToString(jpeg);
            parts.add(c.provider() == Provider.ANTHROPIC
                    ? Map.of("type", "image", "source", Map.of("type", "base64", "media_type", "image/jpeg", "data", data))
                    : Map.of("type", "image_url", "image_url", Map.of("url", "data:image/jpeg;base64," + data)));
        }
        parts.add(Map.of("type", "text", "text", request));
        Map<String, Object> body = body(c, system, List.of(Map.of("role", "user", "content", parts)), 6000);
        if (c.provider() == Provider.ANTHROPIC) body.put("output_config", Map.of("format", Map.of("type", "json_schema", "schema", form)));
        else body.put("response_format", Map.of("type", "json_schema", "json_schema", Map.of("name", "form", "strict", true, "schema", form)));
        return form(measured(c, "bill", body, 180));
    }

    /**
     * A statement's layout, from a copy with every letter and digit hidden: the cloud model you chose if you let it do
     * this, or else the model on this computer. {@link spend.statements.Shape} makes the copy; nothing else may call this.
     */
    public Object layout(String system, String page, Map<String, Object> form) throws IOException {
        Choice chosen = choice(), c = chosen.cloud() && chosen.layouts() ? chosen : Choice.LOCAL;
        Map<String, Object> body = body(c, system, List.of(Map.of("role", "user", "content", page)), 1500);
        if (c.provider() == Provider.ANTHROPIC) body.put("output_config", Map.of("format", Map.of("type", "json_schema", "schema", form)));
        else body.put("response_format", Map.of("type", "json_schema", "json_schema", Map.of("name", "form", "strict", true, "schema", form)));
        return form(measured(c, "statement", body, 120));
    }

    private static Object form(Turn t) {
        try {
            return Json.parse(t.text().strip().replaceAll("^```(?:json)?|```$", ""));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("The model's answer could not be read.");
        }
    }

    /** One turn of a conversation. [tools]: {name, description, inputSchema}, as the tool server lists them. */
    public Turn turn(Choice c, String system, List<?> messages, List<?> tools) throws IOException {
        Map<String, Object> body = body(c, system, messages, 4000);
        List<Object> offered = new ArrayList<>();
        for (Object o : tools) {
            Map<?, ?> t = (Map<?, ?>) o;
            offered.add(c.provider() == Provider.ANTHROPIC
                    ? Store.map("name", t.get("name"), "description", t.get("description"), "input_schema", t.get("inputSchema"))
                    : Map.of("type", "function", "function", Store.map("name", t.get("name"), "description", t.get("description"), "parameters", t.get("inputSchema"))));
        }
        if (!offered.isEmpty()) body.put("tools", offered);
        return measured(c, "question", body, 120);
    }

    /** Sends it, and notes how long it took and how much it used: never what was asked or answered. */
    private Turn measured(Choice c, String kind, Map<String, Object> body, int seconds) throws IOException {
        long t0 = System.nanoTime();
        Turn t = null;
        try {
            return t = read(c, send(c.provider(), key(c.provider()), path(c), body, seconds));
        } finally {
            note(Store.map("day", java.time.LocalDate.now().toString(), "provider", c.provider().code(), "model", body.get("model"), "kind", kind,
                    "ok", t != null, "ms", (System.nanoTime() - t0) / 1_000_000, "in", t == null ? 0 : t.tokensIn(), "out", t == null ? 0 : t.tokensOut()));
        }
    }

    private Path useFile() {
        return dir.resolve("model-use.jsonl");
    }

    private synchronized void note(Map<String, Object> line) {
        try {
            Files.createDirectories(dir);
            Files.writeString(useFile(), Json.write(line) + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            // Counting must never stop an answer.
        }
    }

    /** This month's use of each model: requests, failures, average time and tokens. */
    public synchronized List<Map<String, Object>> used(java.time.YearMonth month) {
        Map<String, long[]> sums = new TreeMap<>();
        try {
            if (Files.exists(useFile()))
                for (String line : Files.readAllLines(useFile()))
                    if (Json.parse(line) instanceof Map<?, ?> m && String.valueOf(m.get("day")).startsWith(month.toString())) {
                        long[] s = sums.computeIfAbsent(m.get("provider") + "|" + m.get("model") + "|" + m.get("kind"), k -> new long[5]);
                        s[0]++;
                        if (!Boolean.TRUE.equals(m.get("ok"))) s[1]++;
                        s[2] += count(m, "ms");
                        s[3] += count(m, "in");
                        s[4] += count(m, "out");
                    }
        } catch (IOException | RuntimeException e) {
            // A damaged line only loses the counts.
        }
        List<Map<String, Object>> out = new ArrayList<>();
        sums.forEach((k, s) -> {
            String[] of = k.split("\\|", 3);
            out.add(Store.map("provider", of[0], "model", of[1], "kind", of[2], "requests", s[0], "failed", s[1], "ms", s[2] / s[0], "in", s[3], "out", s[4]));
        });
        return out;
    }

    /** The answers to a turn's calls, as the messages to add: one for each, or one holding them all. */
    static List<Map<String, Object>> answers(Provider p, List<Call> calls, List<String> results, List<Boolean> failed) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++)
            out.add(p == Provider.ANTHROPIC
                    ? Store.map("type", "tool_result", "tool_use_id", calls.get(i).id(), "content", results.get(i), "is_error", failed.get(i))
                    : Store.map("role", "tool", "tool_call_id", calls.get(i).id(), "content", results.get(i)));
        return p == Provider.ANTHROPIC ? List.of(Store.map("role", "user", "content", out)) : out;
    }

    private static String path(Choice c) {
        return c.provider() == Provider.ANTHROPIC ? "messages" : "chat/completions";
    }

    private static Map<String, Object> body(Choice c, String system, List<?> messages, int most) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", c.provider() == Provider.LOCAL ? Settings.get("llm.model", "local-model") : c.model());
        if (c.provider() == Provider.ANTHROPIC) {
            body.put("system", system);
            body.put("messages", messages);
            body.put("max_tokens", most * 2); // its thinking counts towards this
            return body;
        }
        List<Object> all = new ArrayList<>(List.of(Map.of("role", "system", "content", system)));
        all.addAll(messages);
        body.put("messages", all);
        if (c.provider() == Provider.OPENAI) {
            body.put("max_completion_tokens", most * 2);
            body.put("store", false); // not kept for their logs of calls
        } else if (c.provider() == Provider.LOCAL) {
            body.put("max_tokens", most);
            body.put("temperature", 0);
            body.put("presence_penalty", 0); // a form repeats itself by nature
            body.put("chat_template_kwargs", Map.of("enable_thinking", false));
        }
        return body;
    }

    private static Turn read(Choice c, Object reply) {
        StringBuilder text = new StringBuilder();
        List<Call> calls = new ArrayList<>();
        Map<?, ?> m = reply instanceof Map<?, ?> r ? r : Map.of(), usage = m.get("usage") instanceof Map<?, ?> u ? u : Map.of();
        if (c.provider() == Provider.ANTHROPIC) {
            if ("refusal".equals(m.get("stop_reason"))) throw new IllegalArgumentException("The model declined to answer.");
            if (!(m.get("content") instanceof List<?> blocks)) throw unexpected(c);
            for (Object o : blocks)
                if (o instanceof Map<?, ?> b) {
                    if ("text".equals(b.get("type"))) text.append(b.get("text"));
                    if ("tool_use".equals(b.get("type")) && b.get("input") instanceof Map<?, ?> input)
                        calls.add(new Call(String.valueOf(b.get("id")), String.valueOf(b.get("name")), input));
                }
            return new Turn(answer(text.toString()), calls, Map.of("role", "assistant", "content", blocks), count(usage, "input_tokens"), count(usage, "output_tokens"));
        }
        if (!(m.get("choices") instanceof List<?> choices) || choices.isEmpty() || !(choices.getFirst() instanceof Map<?, ?> first)
                || !(first.get("message") instanceof Map<?, ?> message)) throw unexpected(c);
        if (message.get("refusal") instanceof String s && !s.isBlank()) throw new IllegalArgumentException("The model declined to answer.");
        if (message.get("content") instanceof String s) text.append(s);
        if (message.get("tool_calls") instanceof List<?> list)
            for (Object o : list)
                if (o instanceof Map<?, ?> t && t.get("function") instanceof Map<?, ?> f) {
                    Object given = null;
                    try {
                        given = Json.parse(String.valueOf(f.get("arguments")));
                    } catch (RuntimeException e) {
                        // refused below by the tool's own checks, as a call with no arguments
                    }
                    calls.add(new Call(String.valueOf(t.get("id")), String.valueOf(f.get("name")), given instanceof Map<?, ?> g ? g : Map.of()));
                }
        return new Turn(answer(text.toString()), calls, message, count(usage, "prompt_tokens"), count(usage, "completion_tokens"));
    }

    private static final String THINKING = "(?:think|thinking|thought|thoughts|reasoning)";

    /** Some models write their thinking into the answer, between marks such as &lt;think> and &lt;/think>. Only the answer is kept (Thoughts.kt on the phone). */
    public static String answer(String text) {
        String open = "(?:<" + THINKING + ">|<\\|channel>\\s*" + THINKING + "\\b)", close = "(?:</" + THINKING + ">|<channel\\|>)";
        return text.replaceAll("(?is)" + open + ".*?(?:" + close + "|\\z)", "").replaceFirst("(?is)\\A.*?" + close, "").strip();
    }

    private static long count(Map<?, ?> usage, String key) {
        return usage.get(key) instanceof Long n ? n : 0;
    }

    private static IllegalArgumentException unexpected(Choice c) {
        return new IllegalArgumentException(name(c.provider()) + " gave an unexpected reply.");
    }

    private static String name(Provider p) {
        return p == Provider.LOCAL ? "The local model" : p.label;
    }

    // ------------------------------------------------------------------ the connection

    private static final Set<Integer> AGAIN = Set.of(500, 502, 503, 504, 529);

    private Object send(Provider p, String key, String path, Map<String, Object> body, int seconds) throws IOException {
        URI base = elsewhere.getOrDefault(p, URI.create(p == Provider.LOCAL
                ? Settings.get("llm.url", "http://127.0.0.1:8000").replaceAll("/+$", "") + "/v1/" : p.address));
        if (p == Provider.LOCAL && !List.of("127.0.0.1", "localhost").contains(String.valueOf(base.getHost())))
            throw new IllegalArgumentException("The model address must be on this laptop.");
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(seconds))
                .header("Content-Type", "application/json");
        if (p == Provider.ANTHROPIC) request.header("x-api-key", key).header("anthropic-version", "2026-10-21");
        else if (!key.isEmpty()) request.header("Authorization", "Bearer " + key);
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8));
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            // Often over in seconds, so it is worth asking again. A refused key or a used-up credit is not.
            for (int n = 0; n < 2 && p != Provider.LOCAL && AGAIN.contains(response.statusCode()); n++) {
                if (!elsewhere.containsKey(p)) Thread.sleep(n == 0 ? 1500 : 4000); // a test does not wait
                response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            }
            int status = response.statusCode();
            // The reply's own words are left out: they can repeat what was sent.
            if (status == 401 || status == 403) throw new IllegalArgumentException(name(p) + " refused the key.");
            if (status == 429) throw new IllegalArgumentException(name(p) + " is busy, or your credit there has run out. Try again later.");
            if (status == 404) throw new IllegalArgumentException(name(p) + " does not know that model. Choose another in Settings.");
            if (status == 503 || status == 529) throw new IllegalArgumentException(name(p) + " is overloaded right now. "
                    + (p == Provider.LOCAL ? "Try again in a few minutes." : "This is at their end, not your key or this app. Try again in a few minutes, or choose another model in Settings."));
            if (status != 200) throw new IllegalArgumentException(name(p) + " replied with error " + status + ".");
            return Json.parse(response.body());
        } catch (IOException e) {
            throw new IllegalArgumentException(name(p) + " did not answer. " + (p == Provider.LOCAL ? "Check it is running." : "Check your internet connection."));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted.");
        }
    }
}
