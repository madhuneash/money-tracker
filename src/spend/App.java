package spend;

import spend.money.*;
import spend.statements.*;
import spend.bills.*;
import spend.phone.*;
import spend.assistant.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;

/** Local web server. Listens on this machine only. */
public final class App {
    public static final int MAX_BODY = 5 * 1024 * 1024;

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("check-banks")) {
            if (args.length != 3) {
                System.out.println("Usage: check-banks <application-id> <path-to-private-key.pem>");
                return;
            }
            BankCheck.run(args[1], Path.of(args[2]));
            return;
        }
        if (args.length > 0 && args[0].equals("phone-link")) {
            Path data = Settings.dataFile().toAbsolutePath();
            PhoneLink.main(data.getParent(), data, args.length > 1 && args[1].equals("--forget"));
            return;
        }
        if (args.length > 0 && args[0].equals("describe")) {
            if (args.length != 2) System.out.println("Usage: describe <file.json or file.csv>");
            else System.out.println(Describe.of(Files.readString(Path.of(args[1]))));
            return;
        }
        if (args.length > 0 && args[0].equals("statement-check")) {
            if (args.length != 2 && args.length != 3) System.out.println("Usage: statement-check <statement.pdf> [report.txt]");
            else {
                try {
                    Statements.check(Path.of(args[1]), args.length == 3 ? Path.of(args[2]) : null);
                } catch (IllegalArgumentException e) {
                    System.out.println(e.getMessage());
                }
            }
            return;
        }
        if (args.length > 0 && args[0].equals("pdf-layout")) {
            if (args.length != 2 && args.length != 3) System.out.println("Usage: pdf-layout <statement.pdf> [layout.txt]");
            else PdfText.printLayout(Path.of(args[1]), args.length == 3 ? Path.of(args[2]) : null);
            return;
        }
        if (args.length > 0 && args[0].equals("audit")) {
            // The owner's view of the personal agent's audit log; reads the data folder, so only this account can.
            spend.assistant.AuditLog.main(Settings.dataFile().toAbsolutePath().getParent(), args);
            return;
        }
        int port = Settings.number("port", 8420);
        boolean browser = "on".equals(Settings.get("open.browser", Settings.installed() ? "on" : "off"));
        if (args.length == 0 && browser && running(port)) {
            // Started again from the Start menu while already running: just show it.
            openBrowser(port);
            return;
        }
        Path dataFile = Settings.dataFile();
        Secrets.harden(dataFile.toAbsolutePath().getParent()); // lock the data folder to this user; encrypt the keys and token
        Map<Country, Store> stores = openAll(dataFile);
        Store store = stores.get(Country.UK);
        if (args.length > 0 && args[0].equals("personal-agent")) {
            // Just the read-only tools for a personal agent, without the dashboard.
            if (PersonalAgent.token(dataFile.toAbsolutePath().getParent()) == null) {
                System.out.println("Personal agent access is not set up (data\\personal-agent-token.txt is missing). See docs/ASSISTANT.md.");
                return;
            }
            PersonalAgent.startWhenReady(stores, dataFile.toAbsolutePath().getParent());
            System.out.println("Waiting for WSL; Ctrl+C to stop.");
            Thread.currentThread().join();
            return;
        }
        for (Store each : stores.values()) each.retryBills(); // waiting bills benefit from any improvement in matching
        start(stores, port);
        PersonalAgent.startWhenReady(stores, dataFile.toAbsolutePath().getParent()); // only if set up
        // Off by default: nothing leaves this computer. Set lookup=on (settings file or -D) to let unfamiliar
        // product names be tidied up against Open Food Facts (the name only; see docs/DATA-HANDLING.md).
        if ("on".equals(Settings.get("lookup", "off"))) Thread.ofVirtual().start(() -> lookUpProducts(store));
        System.out.println("Money tracker running at http://localhost:" + port + "  (Ctrl+C to stop)");
        if (Settings.installed()) System.out.println("Your data is in " + dataFile.toAbsolutePath().getParent() + ". Close this window to stop.");
        if (browser) openBrowser(port);
    }

    /** Whether something already answers on this computer at the port. */
    private static boolean running(int port) {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Opens the dashboard in the default browser; a failure only leaves the address on screen. */
    private static void openBrowser(int port) {
        try {
            new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", "http://localhost:" + port).start();
        } catch (IOException e) {
            System.out.println("Open http://localhost:" + port + " in your browser.");
        }
    }

    /** One product every few seconds, well within the service's limit. */
    private static void lookUpProducts(Store store) {
        while (true) {
            long pause = 8_000;
            try {
                if (!checkOneProduct(store)) pause = 60_000;
            } catch (IllegalArgumentException | IOException e) {
                pause = 10 * 60_000; // offline or the service is unwell: try much later
            } catch (RuntimeException e) {
                e.printStackTrace();
                pause = 10 * 60_000;
            }
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    public static boolean checkOneProduct(Store store) throws IOException {
        String name = store.nextProductToCheck();
        if (name == null) return false;
        // A name the search cannot take is put to you rather than retried for ever.
        List<String> found = name.length() > 80 ? List.of() : ProductLookup.search(name);
        store.productChecked(name, found);
        return true;
    }

    /** Replaced by tests so they never call the real thing. */
    public interface Asker {
        public String ask(String prompt) throws IOException;
    }

    /** Your choice of model, kept beside the data. */
    public static volatile Models models = new Models(Settings.dataFile().toAbsolutePath().getParent());
    public static volatile Asker model = prompt -> models.ask(prompt);

    /** Every country's database: the UK one at the data file, the others beside it. */
    public static Map<Country, Store> openAll(Path ukFile) throws IOException {
        Map<Country, Store> stores = new EnumMap<>(Country.class);
        for (Country c : Country.values()) stores.put(c, new Store(c.dataFile(ukFile), c));
        return stores;
    }

    public static HttpServer start(Store store, int port) throws IOException {
        return start(Map.of(store.country, store), port);
    }

    public static HttpServer start(Map<Country, Store> stores, int port) throws IOException {
        // Drop clients that stall, so they cannot tie up the workers. Read once, before the first server.
        System.setProperty("sun.net.httpserver.maxReqTime", "30");
        System.setProperty("sun.net.httpserver.maxRspTime", "600"); // a bill of several pages waits for the model
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        // Handle requests in parallel. The Store methods are synchronized.
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", x -> {
            try {
                handle(stores, x);
            } catch (NumberFormatException e) {
                // Java's own wording ("For input string") means nothing to a person.
                send(x, 400, "application/json", Json.write(Map.of("error", "Enter a valid number.")));
            } catch (java.time.DateTimeException e) {
                send(x, 400, "application/json", Json.write(Map.of("error", friendlyDate(e))));
            } catch (AnyStatement.NeedsBalances e) {
                send(x, 400, "application/json", Json.write(Map.of("error", e.getMessage(), "balances", true)));
            } catch (PdfText.NeedsPassword e) {
                send(x, 400, "application/json", Json.write(Map.of("error", e.getMessage(), "password", true)));
            } catch (IllegalArgumentException e) {
                send(x, 400, "application/json", Json.write(Map.of("error", String.valueOf(e.getMessage()))));
            } catch (Exception e) {
                e.printStackTrace();
                send(x, 500, "application/json", Json.write(Map.of("error", "Something went wrong. See the console.")));
            } finally {
                x.close();
            }
        });
        server.start();
        return server;
    }

    /**
     * A statement read by working out its layout. The first of its kind is shown to be confirmed and named;
     * the answer comes back with the file, which is read and proved again. Later ones import by themselves.
     */
    private static Map<String, Object> learned(Map<Country, Store> stores, AnyStatement.Found f, Map<?, ?> answer, String file) throws IOException {
        Map<String, Object> known = null;
        Country country = stores.containsKey(f.country()) ? f.country() : stores.keySet().iterator().next();
        for (var e : stores.entrySet()) {
            var saved = e.getValue().layout(f.key());
            if (saved.isEmpty()) continue;
            known = saved.get();
            country = e.getKey();
        }
        boolean confirmed = answer.get("account") instanceof String, auto = known != null && (Long) known.get("auto") == 1;
        String account = confirmed ? (String) answer.get("account") : known != null ? (String) known.get("account") : f.suggestedAccount();
        if (confirmed) country = Country.of(answer.get("country") instanceof String c ? c : "");
        Store target = stores.get(country);
        if (target == null) throw new IllegalArgumentException(country.label + " is not set up.");
        Country shown = country;
        if (!confirmed && !auto) {
            long in = 0, out = 0;
            for (Csv.Row r : f.rows()) if (r.pence() > 0) in += r.pence(); else out -= r.pence();
            List<Csv.Row> rows = f.rows();
            return Store.map("learn", true, "account", account, "country", shown.code, "card", f.card(), "read", rows.size(),
                    "from", rows.stream().map(Csv.Row::date).min(Comparator.naturalOrder()).orElseThrow().toString(),
                    "to", rows.stream().map(Csv.Row::date).max(Comparator.naturalOrder()).orElseThrow().toString(),
                    "in", shown.money(in), "out", shown.money(out), "remember", f.known(), "shape", f.shape(),
                    "sample", rows.stream().limit(5).map(r -> Store.map("date", r.date().toString(),
                            "description", Store.mask(r.description()), "amount", (r.pence() < 0 ? "-" : "") + shown.money(Math.abs(r.pence())))).toList());
        }
        if (confirmed) {
            target.saveLayout(f.key(), account, f.known() && !Boolean.FALSE.equals(answer.get("auto")));
            target.saveShape(f.key(), f.shape());
        }
        if (f.opening() != null)
            target.opening(account, f.rows().stream().map(Csv.Row::date).min(Comparator.naturalOrder()).orElseThrow(), f.opening());
        int added = target.add(account, f.rows(), "statement", file);
        return Store.map("added", added, "read", f.rows().size(), "account", account, "country", country.code, "import", target.lastImport(), "learned", true);
    }

    private static void handle(Map<Country, Store> stores, HttpExchange x) throws IOException {
        // Rejecting other host names stops a web page elsewhere from reaching the data through DNS tricks.
        String host = x.getRequestHeaders().getFirst("Host");
        if (host == null || !host.matches("(localhost|127\\.0\\.0\\.1)(:\\d+)?")) {
            send(x, 403, "text/plain", "Forbidden");
            return;
        }
        String path = x.getRequestURI().getPath();
        Map<String, String> query = query(x.getRequestURI().getRawQuery());
        // Each country's money is a separate database; the page says which one it is showing.
        Store store = stores.get(Country.of(query.get("country")));
        if (store == null) throw new IllegalArgumentException("That country is not set up.");

        // HEAD is answered like GET, without the body (see send).
        if (x.getRequestMethod().equals("GET") || x.getRequestMethod().equals("HEAD")) {
            if (path.equals("/")) {
                try (InputStream in = App.class.getResourceAsStream("/web/index.html")) {
                    send(x, 200, "text/html; charset=utf-8", new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            } else if (path.equals("/app.js")) {
                // The page's script, served from this app so the policy can forbid any other script.
                try (InputStream in = App.class.getResourceAsStream("/web/app.js")) {
                    send(x, 200, "text/javascript; charset=utf-8", new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            } else if (path.equals("/api/purchases")) {
                Set<String> shops = new HashSet<>();
                for (String shop : query.getOrDefault("shops", "").split("\\|"))
                    if (!shop.isEmpty()) shops.add(shop);
                send(x, 200, "application/json", Json.write(store.bought(
                        java.time.LocalDate.parse(query.getOrDefault("from", "")),
                        java.time.LocalDate.parse(query.getOrDefault("to", "")), shops, query.getOrDefault("q", ""),
                        query.getOrDefault("type", ""))));
            } else if (path.equals("/api/product")) {
                send(x, 200, "application/json", Json.write(store.product(query.getOrDefault("name", ""),
                        java.time.Year.parse(query.getOrDefault("year", "")).getValue())));
            } else if (path.equals("/api/bill/payments")) {
                send(x, 200, "application/json", Json.write(Map.of("payments", store.paymentsFor(
                        query.getOrDefault("date", ""), Long.parseLong(query.getOrDefault("total", "0"))))));
            } else if (path.equals("/api/layouts")) {
                send(x, 200, "application/json", Json.write(Map.of("layouts", store.layouts())));
            } else if (path.equals("/api/countries")) {
                send(x, 200, "application/json", Json.write(Map.of("countries", stores.keySet().stream()
                        .map(c -> Store.map("code", c.code, "label", c.label, "currency", c.currency, "symbol", c.symbol))
                        .toList())));
            } else if (path.equals("/api/trips")) {
                send(x, 200, "application/json", Json.write(store.trips()));
            } else if (path.equals("/api/refund/options")) {
                send(x, 200, "application/json", Json.write(Store.map("options", store.refundOptions(Objects.requireNonNullElse(query.get("id"), "")))));
            } else if (path.equals("/api/payments")) {
                send(x, 200, "application/json", Json.write(store.payments()));
            } else if (path.equals("/api/models")) {
                send(x, 200, "application/json", Json.write(models.view()));
            } else if (path.equals("/api/summary")) {
                send(x, 200, "application/json", Json.write(store.summary(query.get("month"))));
            } else send(x, 404, "text/plain", "Not found");
            return;
        }

        // Browsers will not add a custom header cross-site, so other web pages cannot post here.
        if (!x.getRequestMethod().equals("POST") || x.getRequestHeaders().getFirst("X-Spend") == null) {
            send(x, 403, "text/plain", "Forbidden");
            return;
        }
        int most = path.equals("/api/restore") ? Backup.LARGEST : MAX_BODY;
        byte[] bytes = x.getRequestBody().readNBytes(most + 1);
        if (bytes.length > most) {
            // The rest is read and dropped: answered half way through sending, a browser shows only "Failed to fetch".
            byte[] rest = new byte[64 * 1024];
            for (long n = 0; n < 512L * 1024 * 1024; ) {
                int got = x.getRequestBody().read(rest);
                if (got < 0) break;
                n += got;
            }
            throw new IllegalArgumentException("File is too large. The most is " + most / (1024 * 1024) + " MB.");
        }
        if (path.equals("/api/backup")) {
            // Every country's data in one locked file. The password is used here and kept nowhere.
            Map<String, byte[]> all = new LinkedHashMap<>();
            String wrong = Backup.problem(text(object(new String(bytes, StandardCharsets.UTF_8)), "password"));
            if (wrong != null) throw new IllegalArgumentException(wrong);
            for (var e : stores.entrySet()) all.put(e.getKey().code, e.getValue().snapshot());
            send(x, 200, "application/octet-stream", Backup.seal(all, text(object(new String(bytes, StandardCharsets.UTF_8)), "password")));
            return;
        }
        if (path.equals("/api/restore")) {
            String password = x.getRequestHeaders().getFirst("X-Backup-Password");
            Map<String, byte[]> all = Backup.open(bytes, password == null ? "" : URLDecoder.decode(password, StandardCharsets.UTF_8));
            for (var e : all.entrySet()) {
                Store target = stores.get(Country.of(e.getKey()));
                if (target != null) target.restore(e.getValue());
            }
            send(x, 200, "application/json", Json.write(Map.of("restored", all.size())));
            return;
        }
        if (path.equals("/api/statement")) {
            // Read in memory only. The bank decides the country, whichever one the page is showing. Only the
            // transactions are kept: the file, its password, and the name, address and account number printed
            // on it are dropped as soon as they are read.
            String password = x.getRequestHeaders().getFirst("X-Pdf-Password");
            if (password != null) password = URLDecoder.decode(password, StandardCharsets.UTF_8);
            try {
                String said = x.getRequestHeaders().getFirst("X-Layout");
                Map<?, ?> answer = said == null ? Map.of() : object(URLDecoder.decode(said, StandardCharsets.UTF_8));
                // Kinds worked out before, and the one the page was just shown, so the model is asked once.
                List<String> shapes = new ArrayList<>();
                if (answer.get("shape") instanceof String s && !s.isEmpty()) shapes.add(s);
                for (Store each : stores.values()) shapes.addAll(each.shapes());
                Statements.Opened opened = Statements.open(bytes, password, answer.get("opening") instanceof String o
                        && answer.get("closing") instanceof String c ? new long[] {Csv.signed(o), Csv.signed(c)} : null, shapes, models::layout);
                if (opened.found() != null) {
                    send(x, 200, "application/json", Json.write(learned(stores, opened.found(), answer, query.get("file"))));
                    return;
                }
                Statements.Read read = opened.known();
                Store target = stores.get(read.country());
                if (target == null) throw new IllegalArgumentException(read.country().label + " is not set up.");
                if (read.opening() != null && !read.rows().isEmpty())
                    target.opening(read.account(), read.rows().stream().map(Csv.Row::date).min(Comparator.naturalOrder()).orElseThrow(),
                            read.opening());
                send(x, 200, "application/json", Json.write(Map.of(
                        "added", target.add(read.account(), read.rows(), "statement", query.get("file")),
                        "read", read.rows().size(), "account", read.account(), "country", read.country().code)));
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
            return;
        }
        String body = new String(bytes, StandardCharsets.UTF_8);

        Object result = Map.of("ok", true);
        if (path.equals("/api/giftcard/screenshot")) {
            send(x, 200, "application/json", Json.write(Screenshot.read(bytes)));
            return;
        }
        // Cards from all chosen screenshots are matched together, so no payment is used twice.
        if (path.equals("/api/giftcard/match")) {
            if (!(object(body).get("entries") instanceof List<?> list) || list.size() > 500)
                throw new IllegalArgumentException("No cards to match.");
            List<Map<String, Object>> entries = new ArrayList<>();
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m) || !(m.get("date") instanceof String date)
                        || !(m.get("shop") instanceof String shop) || !(m.get("ref") instanceof String ref))
                    throw new IllegalArgumentException("A card could not be read.");
                entries.add(Store.map("date", date, "shop", shop, "pence", whole(m, "pence"), "ref", ref));
            }
            store.matchGiftEntries(entries);
            store.holdPending(entries);
            send(x, 200, "application/json", Json.write(Map.of("entries", entries)));
            return;
        }
        if (path.equals("/api/bill/photo")) {
            Map<String, Object> bill = readable(BillHelp.photo(models, bytes, java.time.LocalDate.now()));
            bill.putAll(store.saveBill(bill));
            bill.put("payments", store.paymentsFor((String) bill.get("date"), (Long) bill.get("total") - BillMatch.gift(bill)));
            send(x, 200, "application/json", Json.write(bill));
            return;
        }
        if (path.equals("/api/bill/text")) {
            // Either the pasted words of a receipt, or a PDF of one.
            boolean pdf = bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
            String password = x.getRequestHeaders().getFirst("X-Pdf-Password");
            // A PDF may hold several bills: the first, with the others under "more".
            List<Map<String, Object>> bills = new ArrayList<>();
            for (var read : pdf ? BillHelp.pdf(models, bytes, password == null ? "" : URLDecoder.decode(password, StandardCharsets.UTF_8), java.time.LocalDate.now()) : List.of(Bill.fromText(body)))
                bills.add(readable(new LinkedHashMap<>(read)));
            for (var bill : bills) {
                bill.putAll(store.saveBill(bill));
                bill.put("payments", store.paymentsFor((String) bill.get("date"), (Long) bill.get("total") - BillMatch.gift(bill)));
            }
            if (bills.size() > 1) bills.get(0).put("more", List.copyOf(bills.subList(1, bills.size())));
            send(x, 200, "application/json", Json.write(bills.get(0)));
            return;
        }
        switch (path) {
            case "/api/import" -> {
                String account = query.getOrDefault("account", "").trim();
                if (account.isEmpty()) throw new IllegalArgumentException("Choose an account.");
                List<Csv.Row> rows = Csv.parse(body, "true".equals(query.get("flip")));
                result = Map.of("added", store.add(account, rows, "csv", query.get("file")), "read", rows.size());
            }
            case "/api/receipts" -> {
                List<Receipts.Line> lines = switch (query.getOrDefault("type", "")) {
                    case "amazon" -> Receipts.amazon(body);
                    case "simple" -> Receipts.simple(body);
                    default -> throw new IllegalArgumentException("Choose a receipt type.");
                };
                result = Map.of("added", store.addItems(lines, query.get("file")), "read", lines.size());
            }
            case "/api/ask" -> {
                if (!(object(body).get("question") instanceof String question) || question.isBlank()
                        || question.length() > 300)
                    throw new IllegalArgumentException("Ask a question of up to 300 characters.");
                Models.Choice choice = models.choice();
                if (choice.cloud() && choice.questions()) {
                    result = CloudAnswer.ask(models, new PersonalAgent(stores, "", models.audit()), question, store.country.code, java.time.LocalDate.now());
                    break;
                }
                List<String> names = store.categories().stream().filter(c -> !c.equals(Store.GIFT_CARDS)).toList();
                Query q = Query.fromReply(
                        model.ask(Assistant.prompt(question, java.time.LocalDate.now(), names, store.accountNames())), names, store.accountNames());
                Map<String, Object> answer = store.find(q);
                answer.put("query", q.view());
                result = answer;
            }
            case "/api/models" -> {
                models.choose(object(body));
                result = models.view();
            }
            case "/api/models/key" -> {
                Map<?, ?> m = object(body);
                result = Map.of("models", models.saveKey(text(m, "provider"), text(m, "key")));
            }
            case "/api/models/forget" -> {
                models.forgetKey(text(object(body), "provider"));
                result = models.view();
            }
            case "/api/models/list" -> result = Map.of("models", models.models(text(object(body), "provider")));
            case "/api/advice" -> {
                if (!(object(body).get("month") instanceof String month))
                    throw new IllegalArgumentException("Choose a month.");
                result = Advice.review(store, month, model);
            }
            case "/api/category" -> {
                Map<?, ?> m = object(body);
                String keyword = optional(m, "keyword");
                if (Boolean.TRUE.equals(m.get("similar"))) keyword = store.merchantKeyOf(text(m, "id"));
                result = store.setCategory(text(m, "id"), text(m, "category"), keyword);
            }
            case "/api/rule" -> {
                Map<?, ?> m = object(body);
                store.changeRule(text(m, "old"), text(m, "keyword"), text(m, "category"));
            }
            case "/api/rule/delete" -> store.removeRule(text(object(body), "keyword"));
            case "/api/category/parent" -> {
                Map<?, ?> m = object(body);
                store.setParent(text(m, "category"), optional(m, "parent"));
            }
            case "/api/balance" -> {
                Map<?, ?> m = object(body);
                store.setBalance(text(m, "name"), text(m, "kind"), whole(m, "pence"));
            }
            case "/api/savings/start" -> store.setSavingsStart(whole(object(body), "pence"));
            case "/api/trip" -> {
                Map<?, ?> m = object(body);
                store.saveTrip(Objects.requireNonNullElse(optional(m, "id"), ""), text(m, "name"), text(m, "first"), text(m, "last"), whole(m, "budget"),
                        Objects.requireNonNullElse(optional(m, "limits"), ""));
            }
            // Money received that gave back a payment; without one, that it is not a refund.
            case "/api/refund" -> {
                Map<?, ?> m = object(body);
                store.setRefund(text(m, "refund"), Objects.requireNonNullElse(optional(m, "payment"), ""));
            }
            case "/api/trip/delete" -> store.removeTrip(text(object(body), "id"));
            case "/api/trip/payments" -> {
                Map<?, ?> m = object(body);
                store.setTripPayments(m.get("ids") instanceof List<?> ids ? ids : List.of(), optional(m, "trip"), Objects.requireNonNullElse(optional(m, "kind"), ""));
            }
            case "/api/layout/delete" -> store.forgetLayout(text(object(body), "key"));
            case "/api/import/undo" -> store.removeImport(whole(object(body), "id"));
            case "/api/balance/delete" -> store.removeBalance(text(object(body), "name"));
            case "/api/goal" -> {
                Map<?, ?> m = object(body);
                store.setGoal(text(m, "name"), whole(m, "target"), whole(m, "saved"), optional(m, "due"));
            }
            case "/api/goal/delete" -> store.removeGoal(text(object(body), "name"));
            case "/api/giftcard" -> {
                Map<?, ?> m = object(body);
                store.setGiftCard(text(m, "id"), whole(m, "face"), optional(m, "label"), optional(m, "ref"));
                if (m.get("kind") instanceof String kind) store.setCardKind(text(m, "id"), kind);
            }
            case "/api/giftcard/use" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("date") instanceof String date) || date.isBlank())
                    throw new IllegalArgumentException("Choose the date of the purchase.");
                store.useGiftCard(text(m, "id"), date, text(m, "shop"), whole(m, "value"),
                        text(m, "category"));
            }
            case "/api/giftcard/used" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("ids") instanceof List<?> ids)) throw new IllegalArgumentException("Choose some cards.");
                store.setCardsUsed(ids, text(m, "until"));
            }
            case "/api/giftcard/back" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("cards") instanceof List<?> ids) || ids.isEmpty() || ids.size() > 50) throw new IllegalArgumentException("Choose some cards.");
                for (Object id : ids) store.setCardBack(id instanceof String s ? s : "", text(m, "payment"));
            }
            case "/api/giftcard/notback" -> store.notCardBack(text(object(body), "payment"));
            case "/api/giftcard/link" -> {
                Map<?, ?> m = object(body);
                store.linkGiftPayment(text(m, "payment"), text(m, "card"));
            }
            case "/api/giftcard/mark" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("gift") instanceof Boolean gift)) throw new IllegalArgumentException("Say whether it is a gift card.");
                result = store.markGift(text(m, "id"), gift);
            }
            case "/api/giftcard/paid" -> {
                Map<?, ?> m = object(body);
                String how = text(m, "how");
                if (how.equals("gift")) store.paidByGiftCard(text(m, "id"));
                else if (!how.equals("card") && !how.equals("cash")) throw new IllegalArgumentException("Choose bank card, cash or gift card.");
                else store.notByGiftCard(text(m, "id"), how.equals("cash"));
            }
            case "/api/date" -> {
                Map<?, ?> m = object(body);
                result = Store.map("note", store.setDate(text(m, "id"), text(m, "date")));
            }
            case "/api/giftcard/points" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("date") instanceof String date)) throw new IllegalArgumentException("A date is needed.");
                store.addPointsCard(date, whole(m, "face"), optional(m, "label"), optional(m, "ref"));
            }
            case "/api/giftcard/points/delete" -> store.removePointsCard(text(object(body), "id"));
            case "/api/giftcard/pending/delete" -> store.dropPending(text(object(body), "key"));
            case "/api/reminder/weekly" -> store.weeklyDone();
            case "/api/items" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("items") instanceof List<?> list) || list.size() > 100)
                    throw new IllegalArgumentException("Up to 100 items.");
                List<Receipts.Line> lines = itemLines(list);
                if (m.get("bill") instanceof String bill) store.attachWaiting(bill, text(m, "id"), lines);
                else store.setItems(text(m, "id"), lines, Boolean.TRUE.equals(m.get("unknown")));
            }
            case "/api/bill/add" -> {
                // {"id" of a waiting bill or "", "shop", "date", "total", "tender", "gift", "items"}, as you checked them
                Map<?, ?> m = object(body);
                if (!(m.get("items") instanceof List<?> list) || list.size() > 100) throw new IllegalArgumentException("Up to 100 items.");
                String tender = m.get("tender") instanceof String t && Set.of("card", "cash", "gift").contains(t) ? t : "";
                List<Map<String, Object>> items = new ArrayList<>();
                for (var l : itemLines(list)) {
                    if (l.name().isBlank() || l.name().length() > 60 || l.quantity() < 1 || l.pence() < 0)
                        throw new IllegalArgumentException("Check the item name, quantity and price.");
                    items.add(Store.map("name", l.name(), "quantity", l.quantity(), "pence", l.pence(), "saved", l.saved()));
                }
                if (!text(m, "date").matches("\\d{4}-\\d\\d-\\d\\d")) throw new IllegalArgumentException("Choose the date on the bill.");
                result = store.addChecked(m.get("id") instanceof String id ? id : "", Store.map("shop", text(m, "shop"), "date", text(m, "date"),
                        "total", whole(m, "total"), "tender", tender, "gift", m.get("gift") == null ? 0L : whole(m, "gift"), "items", items));
            }
            case "/api/shop" -> {
                Map<?, ?> m = object(body);
                result = Store.map("note", store.setShop(text(m, "id"), text(m, "shop")));
            }
            case "/api/bill/delete" -> store.dropBill(text(object(body), "id"));
            case "/api/payment/remove" -> store.removeBillPayment(text(object(body), "id"));
            case "/api/product/undo" -> store.undoAutoName(text(object(body), "name"));
            case "/api/product/rename" -> {
                Map<?, ?> m = object(body);
                store.renameProduct(text(m, "from"), text(m, "to"));
            }
            case "/api/product/types" -> {
                // {"name", "types": [...]} sets them; "types": null goes back to what the name suggests
                Map<?, ?> m = object(body);
                Object t = m.get("types");
                if (t != null && !(t instanceof List<?> l && l.size() <= 20 && l.stream().allMatch(String.class::isInstance)))
                    throw new IllegalArgumentException("Food types must be a list of names.");
                store.setFoodTypes(text(m, "name"), t == null ? null : ((List<?>) t).stream().map(String.class::cast).toList());
            }
            case "/api/giftcard/undo" -> store.undoGiftUse(text(object(body), "id"));
            case "/api/budget" -> {
                Map<?, ?> m = object(body);
                if (!(m.get("pence") instanceof Long pence))
                    throw new IllegalArgumentException("Budget must be a number.");
                store.setBudget(text(m, "category"), pence);
            }
            default -> {
                send(x, 404, "text/plain", "Not found");
                return;
            }
        }
        send(x, 200, "application/json", Json.write(result));
    }

    /** Parse failures carry Java's wording; messages written by this app are kept. */
    public static String friendlyDate(java.time.DateTimeException e) {
        String message = String.valueOf(e.getMessage());
        return message.startsWith("Text '") ? "Enter a valid date, such as 2026-11-30." : message;
    }

    /** A text field the request must have. A missing one means the page and server disagree. */
    private static String text(Map<?, ?> m, String key) {
        if (m.get(key) instanceof String s) return s;
        throw new IllegalArgumentException("Something is missing from the request (" + key + "). Reload the page.");
    }

    /** A text field that may be left out. */
    private static String optional(Map<?, ?> m, String key) {
        Object value = m.get(key);
        if (value == null || value instanceof String) return (String) value;
        throw new IllegalArgumentException("Something is wrong in the request (" + key + "). Reload the page.");
    }

    /** Words or a photo with no prices and no total are not a receipt; saving them would leave an empty bill to check. */
    private static List<Receipts.Line> itemLines(List<?> list) {
        List<Receipts.Line> lines = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> item) || !(item.get("name") instanceof String name))
                throw new IllegalArgumentException("Each item needs a name.");
            long quantity = whole(item, "quantity");
            lines.add(new Receipts.Line(java.time.LocalDate.now(), "", name.strip(),
                    (int) Math.min(quantity, 1000), whole(item, "pence"), "",
                    item.get("saved") == null ? 0 : Math.max(0, whole(item, "saved"))));
        }
        return lines;
    }

    /** A bill whose prices are too faint can still be filled in by you, when its shop, date and payment were read. */
    private static Map<String, Object> readable(Map<String, Object> bill) {
        if (((List<?>) bill.get("items")).isEmpty() && Long.valueOf(0).equals(bill.get("total"))
                && ("".equals(bill.get("shop")) || "".equals(bill.get("date")) || "".equals(bill.get("tender"))))
            throw new IllegalArgumentException("No receipt could be read from that. Use the whole receipt, with its prices.");
        return bill;
    }

    private static long whole(Map<?, ?> m, String key) {
        if (m.get(key) instanceof Long n) return n;
        throw new IllegalArgumentException("Enter an amount.");
    }

    private static Map<?, ?> object(String body) {
        if (Json.parse(body) instanceof Map<?, ?> m) return m;
        throw new IllegalArgumentException("Expected a JSON object.");
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String part : raw.split("&")) {
            String[] kv = part.split("=", 2);
            if (kv.length == 2) m.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return m;
    }

    private static void send(HttpExchange x, int status, String type, String body) throws IOException {
        send(x, status, type, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange x, int status, String type, byte[] b) throws IOException {
        x.getResponseHeaders().set("Content-Type", type);
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        // No framing (click tricks), and the page may only talk to this app.
        x.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; script-src 'self'; "
                + "style-src 'unsafe-inline'; img-src data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        x.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        if (x.getRequestMethod().equals("HEAD")) {
            x.sendResponseHeaders(status, -1); // a HEAD reply has no body
            return;
        }
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
    }
}
