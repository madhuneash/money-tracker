package spend.phone;

import spend.*;
import spend.money.*;
import spend.assistant.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Lets the phone app ask the model on this laptop. Run only while needed:
 * {@code java -jar spend.jar phone-link}.
 *
 * The phone sends a question and its category names; the reply is the filter the model made of it.
 * The phone applies the filter to its own data, so no transactions ever come to this laptop.
 *
 * Protection: HTTPS with this laptop's own certificate, which the phone pins when paired; a one-time
 * pairing code; a secret token per phone (only a hash is stored here); home network and Tailscale
 * addresses only; and request limits.
 */
public final class PhoneLink {
    public static final int PORT = 8443;
    private static final long CODE_LIFETIME_MS = 10 * 60_000;
    private static final int MAX_BODY = 16 * 1024;
    private static final int MAX_SYNC = 8 * 1024 * 1024;
    /** Up to three pages of a bill, as pictures. */
    private static final int MAX_PICTURES = 3;

    private final Path dir;
    private final Path tokens;
    /** The laptop's data for each country, for syncing; empty in tests that only pair and ask. */
    private final Map<Country, Store> stores;
    private final SecureRandom random = new SecureRandom();
    private String code;
    private long codeExpires;
    private int wrongCodes;
    private final Map<String, Deque<Long>> recent = new ConcurrentHashMap<>();

    /** Replaced by tests so they never call the real model. */
    public static volatile App.Asker model = prompt -> App.models.ask(prompt);

    public PhoneLink(Path dir) {
        this(dir, Map.of());
    }

    public PhoneLink(Path dir, Store store) {
        this(dir, store == null ? Map.of() : Map.of(store.country, store));
    }

    public PhoneLink(Path dir, Map<Country, Store> stores) {
        this.stores = stores;
        this.dir = dir;
        this.tokens = dir.resolve("phone-tokens.txt");
    }

    public static void main(Path dir, Path dataFile, boolean forget) throws Exception {
        spend.Secrets.harden(dir); // lock the data folder to this user, whichever way the app is started
        PhoneLink link = new PhoneLink(dir, forget ? Map.of() : App.openAll(dataFile));
        if (forget) {
            Files.deleteIfExists(link.tokens);
            System.out.println("Paired phones forgotten. Pair again from the phone to use the link.");
            return;
        }
        HttpsServer server = link.start(new InetSocketAddress(PORT));
        System.out.println("Phone link running on port " + PORT + ". Press Ctrl+C to stop.");
        System.out.println("Laptop address for the phone: " + String.join(" or ", addresses()));
        System.out.println("Certificate check (the phone shows the same): " + link.fingerprint());
        System.out.println("Pairing code, valid 10 minutes: " + link.newCode());
        System.out.println("Phones already paired: " + link.paired());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
    }

    public HttpsServer start(InetSocketAddress address) throws Exception {
        KeyStore keys = keyStore();
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, secret());
        SSLContext tls = SSLContext.getInstance("TLSv1.3");
        tls.init(kmf.getKeyManagers(), null, random);
        HttpsServer server = HttpsServer.create(address, 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters p = tls.getDefaultSSLParameters();
                p.setProtocols(new String[]{"TLSv1.3"});
                params.setSSLParameters(p);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", x -> {
            try {
                handle(x);
            } catch (IllegalArgumentException e) {
                send(x, 400, Map.of("error", String.valueOf(e.getMessage())));
            } catch (Exception e) {
                e.printStackTrace();
                send(x, 500, Map.of("error", "Something went wrong on the laptop."));
            } finally {
                x.close();
            }
        });
        server.start();
        return server;
    }

    private void handle(HttpExchange x) throws IOException {
        if (!allowed(x.getRemoteAddress().getAddress())) {
            send(x, 403, Map.of("error", "Only phones on your own network can connect."));
            return;
        }
        if (!x.getRequestMethod().equals("POST")) {
            send(x, 405, Map.of("error", "Not allowed."));
            return;
        }
        int max = x.getRequestURI().getPath().matches("/sync|/bill") ? MAX_SYNC : MAX_BODY;
        byte[] bytes = x.getRequestBody().readNBytes(max + 1);
        if (bytes.length > max) throw new IllegalArgumentException("Too large.");
        if (!(Json.parse(new String(bytes, StandardCharsets.UTF_8)) instanceof Map<?, ?> body))
            throw new IllegalArgumentException("Expected a JSON object.");

        String path = x.getRequestURI().getPath();
        if (path.equals("/pair")) {
            if (!limit("pair:" + x.getRemoteAddress().getAddress().getHostAddress(), 5)) {
                send(x, 429, Map.of("error", "Too many tries. Wait a minute."));
                return;
            }
            send(x, 200, Map.of("token", pair(body.get("code") instanceof String s ? s : "")));
            return;
        }
        String token = Optional.ofNullable(x.getRequestHeaders().getFirst("Authorization"))
                .filter(h -> h.startsWith("Bearer ")).map(h -> h.substring(7)).orElse("");
        if (!known(token)) {
            send(x, 401, Map.of("error", "This phone is not paired, or was forgotten. Pair it again."));
            return;
        }
        if (!limit("token:" + hash(token), 20)) {
            send(x, 429, Map.of("error", "Too many questions. Wait a minute."));
            return;
        }
        switch (path) {
            case "/hello" -> send(x, 200, Map.of("ok", true));
            case "/ask" -> send(x, 200, Map.of("query", ask(body)));
            case "/bill" -> send(x, 200, Map.of("bill", bill(body)));
            case "/sync" -> {
                // Each country syncs with its own database. A phone older than 1.7 sends no country: the UK.
                Store store = stores.get(Country.of(body.get("country") instanceof String c ? c : null));
                if (store == null) throw new IllegalArgumentException("Syncing is not available.");
                List<?> none = List.of();
                // Before the payments: it says which waiting bills were already paid together.
                store.mergeOrders(body.get("orders") instanceof List<?> o ? o : none);
                store.mergeDates(body.get("dates") instanceof List<?> d ? d : none);
                store.mergeShops(body.get("shops") instanceof List<?> s ? s : none);
                store.mergeRuleChanges(body.get("ruleChanges") instanceof List<?> r ? r : none);
                Map<String, Object> reply = new LinkedHashMap<>(store.syncWithPhone(
                        body.get("transactions") instanceof List<?> t ? t : none,
                        body.get("rules") instanceof Map<?, ?> r ? r : Map.of(),
                        body.get("budgets") instanceof Map<?, ?> b ? b : Map.of(),
                        body.get("deleted") instanceof List<?> d ? d : none,
                        body.get("items") instanceof List<?> i ? i : none,
                        body.get("budgetList") instanceof List<?> l ? l : none,
                        body.get("itemsEdited") instanceof List<?> e ? e : none,
                        body.get("categoryParents") instanceof Map<?, ?> p ? p : Map.of()));
                // Gift card changes made on the phone (after its payments are in), then the cards as they now
                // stand, and the payments again: linking one changes what it cost.
                List<?> giftActions = body.get("giftActions") instanceof List<?> g ? g : none;
                reply.put("giftFailed", store.applyGiftActions(giftActions));
                reply.put("giftActionsDone", giftActions.size());
                reply.put("giftCards", store.giftCards());
                reply.put("giftNotBack", store.notCardBacks());
                reply.put("giftMoved", store.giftMoved());
                if (!giftActions.isEmpty()) reply.put("transactions", store.linesForPhone());
                // Opening balances from statements read on either side; the earlier one wins.
                store.mergeOpenings(body.get("openings") instanceof List<?> o ? o : none);
                reply.put("openings", store.openings());
                store.mergeSavingsStart(body.get("savingsStart"));
                reply.put("savingsStart", store.savingsStartForPhone());
                store.mergeRefunds(body.get("refunds"));
                reply.put("refunds", store.refundsForPhone());
                store.mergeTrips(body.get("trips"));
                reply.put("trips", store.tripsForPhone());
                reply.put("orders", store.ordersForPhone());
                reply.put("dates", store.datesForPhone());
                reply.put("shops", store.shopsForPhone());
                store.mergeLayouts(body.get("layouts") instanceof List<?> l ? l : none);
                reply.put("layouts", store.layoutsForPhone());
                // Tells the phone which countries this laptop keeps apart, so it syncs each of them.
                reply.put("countries", stores.keySet().stream().map(c -> c.code).toList());
                send(x, 200, reply);
                System.out.println("Synced " + store.country.label + " with the phone.");
            }
            default -> send(x, 404, Map.of("error", "Not found."));
        }
    }

    /** A bill the phone could not read, read here by the model and handed back. Nothing of it is kept on the laptop. */
    private static Map<String, Object> bill(Map<?, ?> body) throws IOException {
        if (!(body.get("pictures") instanceof List<?> list) || list.isEmpty() || list.size() > MAX_PICTURES
                || !list.stream().allMatch(String.class::isInstance)) throw new IllegalArgumentException("Send one to three pictures.");
        List<byte[]> pictures = list.stream().map(p -> Base64.getDecoder().decode((String) p)).toList();
        // What the phone made out, checked for a statement too.
        List<String> seen = body.get("seen") instanceof List<?> rows ? rows.stream().limit(400).filter(String.class::isInstance).map(String.class::cast).toList() : List.of();
        Map<String, Object> bill = spend.bills.BillHelp.pictures(App.models, pictures, seen, LocalDate.now());
        if (bill == null) throw new IllegalArgumentException("The laptop's model could not read it either.");
        return bill;
    }

    /** The model turns the question into a filter, checked against the phone's own category names. */
    public Map<String, Object> ask(Map<?, ?> body) throws IOException {
        if (!(body.get("question") instanceof String question) || question.isBlank() || question.length() > 300)
            throw new IllegalArgumentException("Ask a question of up to 300 characters.");
        if (!(body.get("categories") instanceof List<?> list) || list.size() > 80
                || !list.stream().allMatch(c -> c instanceof String s && s.length() <= 40))
            throw new IllegalArgumentException("Bad category list.");
        List<String> categories = list.stream().map(String.class::cast).toList();
        LocalDate today = body.get("today") instanceof String t ? LocalDate.parse(t) : LocalDate.now();
        return Query.fromReply(model.ask(Assistant.prompt(question, today, categories)), categories).view();
    }

    public synchronized String newCode() {
        code = String.format("%08d", random.nextInt(100_000_000));
        codeExpires = System.currentTimeMillis() + CODE_LIFETIME_MS;
        wrongCodes = 0;
        return code.substring(0, 4) + " " + code.substring(4);
    }

    /** One code, one phone. After 5 wrong codes the link must be restarted for a new one. */
    public synchronized String pair(String given) throws IOException {
        String clean = given.replaceAll("\\s", "");
        if (code == null || System.currentTimeMillis() > codeExpires || wrongCodes >= 5)
            throw new IllegalArgumentException("The pairing code has expired. Restart the phone link on the laptop for a new one.");
        if (!MessageDigest.isEqual(clean.getBytes(StandardCharsets.UTF_8), code.getBytes(StandardCharsets.UTF_8))) {
            wrongCodes++;
            throw new IllegalArgumentException("Wrong pairing code.");
        }
        code = null;
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Files.writeString(tokens, hash(token) + System.lineSeparator(), StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        System.out.println("A phone was paired.");
        return token;
    }

    private boolean known(String token) throws IOException {
        if (token.length() < 40 || !Files.exists(tokens)) return false;
        String h = hash(token);
        for (String line : Files.readAllLines(tokens))
            if (MessageDigest.isEqual(line.strip().getBytes(StandardCharsets.UTF_8), h.getBytes(StandardCharsets.UTF_8))) return true;
        return false;
    }

    private int paired() throws IOException {
        return Files.exists(tokens) ? (int) Files.readAllLines(tokens).stream().filter(l -> !l.isBlank()).count() : 0;
    }

    /** At most [perMinute] requests a minute for each key. */
    private boolean limit(String key, int perMinute) {
        long now = System.currentTimeMillis();
        Deque<Long> times = recent.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > 60_000) times.pollFirst();
            if (times.size() >= perMinute) return false;
            times.addLast(now);
            return true;
        }
    }

    /** Home networks (10.x, 172.16-31.x, 192.168.x), Tailscale (100.64-127.x) and this laptop. */
    public static boolean allowed(InetAddress a) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress()) return true;
        byte[] b = a.getAddress();
        return b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
    }

    private static List<String> addresses() throws IOException {
        List<String> out = new ArrayList<>();
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!n.isUp() || n.isLoopback()) continue;
            for (InetAddress a : Collections.list(n.getInetAddresses()))
                if (a instanceof Inet4Address && allowed(a)) out.add(a.getHostAddress());
        }
        return out.isEmpty() ? List.of("(no network found)") : out;
    }

    // ------------------------------------------------------------ certificate

    private char[] secret() throws IOException {
        Path file = dir.resolve("phone-link.secret");
        if (!Files.exists(file)) {
            byte[] raw = new byte[24];
            random.nextBytes(raw);
            spend.Secrets.writeSecret(file, Base64.getUrlEncoder().withoutPadding().encodeToString(raw));
        }
        // Never made anew when it cannot be opened: every paired phone would stop trusting this laptop without a word.
        String secret = spend.Secrets.readSecret(file);
        if (secret == null || secret.isEmpty()) throw new IOException("The phone link's key could not be opened. It works only on the computer and "
                + "Windows account that made it. To start afresh, delete phone-link.p12 and phone-link.secret in the data folder and pair the phone again.");
        return secret.toCharArray();
    }

    /** Made once with the JDK's keytool; the private key never leaves this folder. */
    private KeyStore keyStore() throws Exception {
        Path file = dir.resolve("phone-link.p12");
        char[] secret = secret();
        if (!Files.exists(file)) {
            String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
            Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "link", "-keyalg", "EC", "-groupname", "secp256r1",
                    "-sigalg", "SHA256withECDSA", "-validity", "3650", "-dname", "CN=Money tracker laptop",
                    "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(secret),
                    "-keypass", new String(secret)).redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) throw new IOException("Could not make the certificate: " + output);
        }
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            ks.load(in, secret);
        }
        return ks;
    }

    /** First 16 bytes of the certificate's SHA-256, in groups, for comparing by eye. */
    public String fingerprint() throws Exception {
        Certificate cert = keyStore().getCertificate("link");
        return groups(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
    }

    public static String groups(byte[] digest) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 16; i += 2) {
            if (i > 0) s.append(' ');
            s.append(String.format("%02X%02X", digest[i], digest[i + 1]));
        }
        return s.toString();
    }

    public static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void send(HttpExchange x, int status, Map<String, ?> body) throws IOException {
        byte[] b = Json.write(body).getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
    }
}
