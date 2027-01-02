package spend;

import spend.money.*;
import spend.statements.*;

import static spend.TestKit.list;
import static spend.TestKit.map;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Clicks through the laptop dashboard in a real browser: Microsoft Edge, run unseen, driven through
 * its debugging connection. Uses a fresh database of made-up payments. Skipped, with a note, when
 * Edge is not installed.
 */
public class WebTest {
    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("WebTest");
        Path edge = findEdge();
        if (edge == null) {
            System.out.println("WebTest: skipped, Microsoft Edge not found.");
            return;
        }
        Path dir = TestKit.tempDir("web");
        Store store = new Store(dir.resolve("web.db"));
        store.add("Monzo", Csv.parse("""
                Date,Description,Amount
                01/11/2026,TESCO STORES 1234,-45.20
                03/11/2026,ACME LTD SALARY,2500.00
                08/11/2026,EE MOBILE,-20.00
                10/11/2026,COFFEE HOUSE LONDON,-3.50
                14/11/2026,AMAZON MARKETPLACE,-18.99
                12/10/2026,TESCO STORES 1234,-30.00
                """, false), "csv", "made-up.csv");
        App.model = prompt -> "{\"categories\":[\"Groceries\"],\"from\":\"2026-11-01\",\"to\":\"2026-11-30\",\"groupBy\":\"none\"}";
        var server = App.start(store, 0);
        String base = "http://localhost:" + server.getAddress().getPort() + "/";
        Process browser = new ProcessBuilder(edge.toString(), "--headless=new", "--disable-gpu", "--no-first-run",
                "--no-default-browser-check", "--disable-extensions", "--disable-sync", "--window-size=1400,1000",
                "--user-data-dir=" + dir.resolve("profile"), "--remote-debugging-port=0", "about:blank")
                .redirectErrorStream(true).redirectOutput(dir.resolve("edge.log").toFile()).start();
        try (Cdp page = Cdp.open(dir.resolve("profile"))) {
            run(t, page, base);
            orderDates(t, page, base, store);
            correctedBill(t, page, base, store);
            everySize(t, page, dir);
            newcomer(t, page, dir);
        } catch (Exception e) {
            e.printStackTrace();
            t.eq("no exception", e.toString(), "suite ran to the end");
        } finally {
            browser.destroy();
            browser.waitFor(10, TimeUnit.SECONDS);
            server.stop(0);
        }
        System.exit(t.finish());
    }

    /** An empty app says where to begin, and shows nothing that only some people have. */
    static void newcomer(TestKit t, Cdp page, Path dir) throws Exception {
        Store store = new Store(dir.resolve("new.db"));
        var server = App.start(store, 0);
        try {
            page.go("http://localhost:" + server.getAddress().getPort() + "/#/overview");
            page.waitFor("!$('firstStep').hidden");
            t.eq(true, page.eval("$('kpis').hidden"), "no row of zeros");
            t.eq("", page.eval("$('account').value"), "no bank chosen for you");
            t.eq("Current account,Credit card,Savings account", page.eval("[...$('accountNames').options].map(o => o.value).join()"), "plain names to choose from");
            page.eval("$('firstImport').click()");
            page.waitFor("location.hash === '#/import'");
            store.opening("Northgate current", java.time.LocalDate.of(2026, 11, 1), 10000);
            store.add("Northgate current", Csv.parse("02/11/2026,SALARY,2000.00\n03/11/2026,TO SAVINGS POT,-200.00\n04/11/2026,CREDIT CARD PAYMENT,-50.00\n", false), "statement", "northgate-2026-11.pdf");
            store.saveBill(new java.util.HashMap<>(Store.map("shop", "Corner Cafe", "date", "2026-11-05", "total", 600L, "tender", "card", "items",
                    List.of(Store.map("name", "Coffee", "quantity", 1, "pence", 600L)))));
            page.go("http://localhost:" + server.getAddress().getPort() + "/?again#/overview");
            page.waitFor("$('kpis').innerText.toLowerCase().includes('carried forward')");
            t.eq(true, page.eval("$('firstStep').hidden"), "begun");
            t.eq(false, page.eval("document.querySelector('main').innerText.includes('India')"), "nothing about India");
            t.eq(true, page.eval("$('kpis').innerText.includes('£50.00 moved to an account or card with no statement here')"), "a repayment to a card not here is said");
            t.eq("Northgate current", page.eval("$('accountNames').options[0].value"), "your own account first");
            page.eval("location.hash = '#/goals'");
            page.waitFor("document.body.innerText.includes('£2,044.00')"); // 100 + 2000 - 200 - 50 - 6, and 200 saved
            page.eval("location.hash = '#/transactions'");
            page.waitFor("$('transactions').innerText.includes('Corner Cafe')");
            page.eval("[...[...$('transactions').rows].find(r => r.innerText.includes('Corner Cafe')).querySelectorAll('button')].find(b => b.textContent === 'Remove').click()");
            page.waitFor("$('transactions').innerText.includes('Yes, remove')");
            page.eval("[...$('transactions').querySelectorAll('button')].find(b => b.textContent === 'Yes, remove').click()");
            page.waitFor("!$('transactions').innerText.includes('Corner Cafe')");
            page.eval("$('gear').click(); $('backupMake').click()");
            t.eq("Choose a password for the backup first.", page.eval("$('backupResult').textContent"), "a backup needs a password");
            page.eval("$('backupPassword').value = 'short'; $('backupMake').click()");
            page.waitFor("$('backupResult').textContent.includes('at least 10')");
            page.eval("$('backupPassword').value = 'madeup password'; $('backupMake').click()");
            page.waitFor("$('backupResult').textContent.startsWith('Saved to your downloads as money-tracker-laptop-')");
            t.eq("[]", page.errors.toString(), "no page errors");
        } finally {
            server.stop(0);
        }
    }

    /** Ordered on 31 August and paid on 2 September: listed in September with its order date, and pointed to from August. */
    static void orderDates(TestKit t, Cdp page, String base, Store store) throws Exception {
        store.add("Monzo", Csv.parse("02/09/2026,AMAZON* AB1,-41.00\n05/09/2026,CORNER SHOP,-3.00\n20/08/2026,CORNER SHOP,-2.00\n", false));
        store.saveBill(new java.util.HashMap<>(Store.map("shop", "Amazon", "date", "2026-08-31", "total", 4100L, "tender", "", "items",
                List.of(Store.map("name", "Lamp", "quantity", 1, "pence", 4100L)))));
        page.go(base);
        page.waitFor("[...$('month').options].some(o => o.value === '2026-08')");
        page.eval("document.querySelector('.tab[data-tab=\"transactions\"]').click(); $('month').value = '2026-08'; $('month').onchange()");
        page.waitFor("$('transactions').innerText.includes('ordered 31 Aug 2026')");
        if (System.getProperty("dialog.picture") != null)
            Files.write(java.nio.file.Path.of(System.getProperty("dialog.picture") + ".orders.png"),
                    java.util.Base64.getDecoder().decode((String) page.call("Page.captureScreenshot", java.util.Map.of("format", "png")).get("data")));
        page.eval("[...$('transactions').querySelectorAll('button.link')].find(b => !b.textContent.startsWith('Refund')).click()");
        page.waitFor("$('month').value === '2026-09' && $('transactions').innerText.includes('Ordered 31 August 2026')");
        page.eval("$('txnSearch').value = '31 aug'; $('txnSearch').oninput()");
        page.waitFor("$('txnSummary').textContent.includes('found, in all dates')");
        t.yes(page.eval("$('transactions').innerText").toString().contains("AMAZON") && !page.eval("$('transactions').innerText").toString().contains("CORNER"),
                "found by the day it was ordered");
        page.eval("$('txnSearch').value = ''; $('txnSearch').oninput()");
        if (System.getProperty("dialog.picture") != null)
            Files.write(java.nio.file.Path.of(System.getProperty("dialog.picture") + ".paid.png"),
                    java.util.Base64.getDecoder().decode((String) page.call("Page.captureScreenshot", java.util.Map.of("format", "png")).get("data")));
    }

    /** A bill whose year was read wrongly and whose "Visa" was a gift card: both put right on its row. */
    static void correctedBill(TestKit t, Cdp page, String base, Store store) throws Exception {
        store.saveBill(new java.util.HashMap<>(Store.map("shop", "Gadgetshop", "date", "2026-11-20", "total", 30000L, "tender", "", "gift", 25000L, "items",
                List.of(Store.map("name", "Monitor", "quantity", 1, "pence", 30000L)))));
        page.go(base);
        page.waitFor("[...$('month').options].some(o => o.value === '2026-11')");
        page.eval("document.querySelector('.tab[data-tab=\"transactions\"]').click(); $('month').value = '2026-11'; $('month').onchange()");
        page.waitFor("$('transactions').innerText.includes('Gadgetshop')");
        String row = "[...$('transactions').rows].find(r => r.innerText.includes('Gadgetshop'))";
        t.yes(page.eval(row + ".innerText").toString().contains("£50.00 awaiting its statement"), "part by gift card");
        page.eval("[..." + row + ".querySelectorAll('button')].find(b => b.textContent === 'The £50.00 was a gift card too').click()");
        page.eval("[..." + row + ".querySelectorAll('button')].find(b => b.textContent === 'Yes, gift card').click()");
        page.waitFor("$('transactions').innerText.includes('£50.00 by another gift card')");
        t.yes(page.eval(row + ".innerText").toString().contains("£300.00"), "still one payment at its full value");
        page.eval("[..." + row + ".querySelectorAll('button')].find(b => b.textContent === 'Change date').click(); " + row + ".querySelector('input[type=date]').value = '2025-11-20'");
        if (System.getProperty("dialog.picture") != null)
            Files.write(java.nio.file.Path.of(System.getProperty("dialog.picture") + ".date.png"),
                    java.util.Base64.getDecoder().decode((String) page.call("Page.captureScreenshot", java.util.Map.of("format", "png")).get("data")));
        page.eval("[..." + row + ".querySelectorAll('button')].find(b => b.textContent === 'Save date').click()");
        page.waitFor("[...$('month').options].some(o => o.value === '2025-11') && !$('transactions').innerText.includes('Gadgetshop')");
        page.eval("$('month').value = '2025-11'; $('month').onchange()");
        page.waitFor("$('transactions').innerText.includes('Gadgetshop') && $('transactions').innerText.includes('2025-11-20')");

        // ---- a bill whose shop was not read is filled in and added; its shop can be corrected later
        page.eval("document.querySelector('.tab[data-tab=\"groceries\"]').click(); $('receiptText').value = 'Customer copy\\nTea 3.00\\nTOTAL 3.00\\n19/11/2025'; $('readText').click()");
        page.waitFor("$('billResult').innerText.includes('Add to payments')");
        String add = "[...$('billResult').querySelectorAll('button')].find(b => b.textContent === 'Add to payments').click()";
        page.eval(add);
        page.waitFor("$('billResult').innerText.includes('Type the shop name first.')");
        page.eval("$('billResult').querySelector('input[type=text]').value = 'Corner Shop'; " + add);
        page.waitFor("$('billResult').innerText.includes('Added to your payments')");
        page.eval("document.querySelector('.tab[data-tab=\"transactions\"]').click()");
        page.waitFor("$('transactions').innerText.includes('Corner Shop')");
        String corner = "[...$('transactions').rows].find(r => r.innerText.includes('Corner Shop'))";
        page.eval("[..." + corner + ".querySelectorAll('button')].find(b => b.textContent === 'Change shop').click(); " + corner + ".querySelector('input[type=text]').value = 'Tea House'");
        page.eval("[..." + corner + ".querySelectorAll('button')].find(b => b.textContent === 'Save shop').click()");
        page.waitFor("$('transactions').innerText.includes('Tea House') && !$('transactions').innerText.includes('Corner Shop')");

        // ---- old gift cards marked as used up, and put back
        store.add("Monzo", Csv.parse("02/10/2025,VOUCHERSTORE,-80.00\n03/12/2025,VOUCHERSTORE,-80.00\n", false));
        long spent = store.linesForPhone().size();
        page.go(base);
        page.waitFor("$('giftCards').querySelectorAll('details').length === 2");
        page.eval("$('usedBefore').value = '2025-12-01'; $('usedBefore').oninput()");
        t.eq("1 card with £80.00 left on it.", page.eval("$('usedNote').textContent"), "says what it will close");
        page.eval("$('markUsed').click()");
        page.waitFor("$('giftCards').textContent.includes('1 used up')");
        t.eq(spent, (long) store.linesForPhone().size(), "no spending made up");
        t.eq("2025-11-30", store.giftCards().get(1).get("closed"), "bills until then can still go on it");
        page.eval("[...$('toast').querySelectorAll('button')].find(b => b.textContent === 'Undo').click()");
        page.waitFor("!$('giftCards').textContent.includes('1 used up')");
        t.eq(8000L, store.giftCards().get(1).get("left"), "put back");
    }

    /** A fuller invented household: empty forms, messages, Undo, Esc and the groceries checks, then every page at three sizes. */
    static void everySize(TestKit t, Cdp page, Path dir) throws Exception {
        Store store = new Store(dir.resolve("sizes.db"));
        Screenshots.fill(store);
        store.saveBill(new java.util.HashMap<>(Store.map("shop", "Gadgetshop", "date", "2026-12-03", "total", 30000L, "tender", "", "gift", 0L, "items",
                List.of(Store.map("name", "Monitor", "quantity", 1, "pence", 30000L)))));
        store.saveBill(new java.util.HashMap<>(Store.map("shop", "Kettle and Lamp Warehouse", "date", "2026-12-04", "total", 4500L, "tender", "gift", "gift", 0L, "items",
                List.of(Store.map("name", "Kettle", "quantity", 1, "pence", 4500L)))));
        store.addItems(spend.bills.Receipts.simple("date,store,item,quantity,total\n05/12/2026,Bookbarn,Atlas,1,12.00\n05/12/2026,Lidl,Oat milk,2,3.10\n"));
        var server = App.start(store, 0);
        String base = "http://localhost:" + server.getAddress().getPort() + "/";
        try {
            page.go(base);
            page.waitFor("latest && latest.month === '2026-12' && $('transactions').innerText !== undefined && $('trips').children.length > 0");

            // ---- a message goes with its page, and can be closed
            tab(page, "import");
            for (String[] b : new String[][] {{"importReceipt", "Choose a receipt file first.", "receiptStatus"}, {"import", "Choose a CSV file first.", "status"},
                    {"importStatements", "Choose one or more PDFs first.", "statementResults"}}) {
                page.eval("$('" + b[0] + "').click()");
                t.eq(b[1], page.eval("$('toast').textContent"), "says so: " + b[0]);
                t.eq(b[1], page.eval("$('" + b[2] + "').textContent"), "and beside the button: " + b[0]);
            }
            t.yes((Boolean) page.eval("$('toast').classList.contains('show')"), "message shown");
            page.eval("location.hash = '#/overview'");
            page.waitFor("!$('toast').classList.contains('show') && getComputedStyle($('toast')).visibility === 'hidden'");
            tab(page, "import");
            page.eval("$('import').click()");
            tab(page, "spending");
            t.eq(false, page.eval("$('toast').classList.contains('show')"), "gone after clicking another page");
            page.eval("$('budgetAmount').value = ''; $('budget').click(); document.querySelector('#toast .close').click()");
            t.eq(false, page.eval("$('toast').classList.contains('show')"), "closed by its button");

            // ---- empty forms say what they need
            for (String[] f : new String[][] {{"trips", "tripForm", "tripStatus", "Enter a name for the trip.", "tripName"},
                    {"goals", "balanceForm", "balanceStatus", "Enter a name for the balance.", "balanceName"},
                    {"goals", "goalForm", "goalStatus", "Enter a name for the goal.", "goalName"},
                    {"insights", "ask", "answer", "Type a question first.", "question"}}) {
                tab(page, f[0]);
                page.eval("$('" + f[1] + "').querySelector('button:not([type=button])').click()");
                t.eq(f[3], page.eval("$('" + f[2] + "').textContent"), "empty form explained: " + f[1]);
                t.eq(f[4], page.eval("document.activeElement.id"), "and taken to the field: " + f[1]);
            }
            tab(page, "goals");
            page.eval("$('goalName').value = 'Boat'; $('goalForm').dispatchEvent(new Event('input')); $('goalForm').requestSubmit()");
            t.eq("Enter the target amount.", page.eval("$('goalStatus').textContent"), "then the next thing missing");
            t.eq(2, store.summary("2026-12").get("goals") instanceof List<?> g ? g.size() : -1, "nothing saved");

            // ---- Paid by gift card can be undone where it was done
            tab(page, "transactions");
            String row = "[...$('transactions').rows].find(r => r.innerText.includes('Gadgetshop'))", press = row + ".querySelectorAll('button')].find(b => b.textContent === ";
            page.eval("[..." + press + "'Paid by gift card').click()");
            t.yes(page.eval(row + ".innerText").toString().contains("Was £300.00 paid by gift card?"), "asks first");
            Thread.sleep(300);
            t.eq("Awaiting statement", page.eval("latest.transactions.find(x => x.description === 'Gadgetshop').account"), "nothing changed by the first click");
            page.eval("[..." + press + "'Cancel').click()");
            page.eval("[..." + press + "'Paid by gift card').click()");
            key(page, "Escape");
            t.eq(false, page.eval(row + ".innerText.includes('paid by gift card?')"), "Esc closes the question");
            t.eq(0, store.summary("2026-12").get("transactions") instanceof List<?> l ? (int) l.stream().filter(x -> "Gadgetshop".equals(((Map<?, ?>) x).get("description")) && "Gift card".equals(((Map<?, ?>) x).get("account"))).count() : -1, "still not a gift card");
            page.eval("[..." + press + "'Paid by gift card').click()");
            page.eval("[..." + press + "'Yes, gift card').click()");
            page.waitFor(row + ".innerText.includes('Not paid by gift card')");
            page.eval("hideToast(); [..." + press + "'Not paid by gift card').click()");
            page.waitFor(row + ".innerText.includes('Awaiting statement') && $('toast').textContent === 'Put back.'");
            page.eval("[..." + press + "'Paid by gift card').click()");
            page.eval("[..." + press + "'Yes, gift card').click()");
            page.waitFor(row + ".innerText.includes('Gift card') && $('toast').textContent.includes('now counted as paid by gift card')");
            page.eval("document.querySelector('#toast button').click()");
            page.waitFor(row + ".innerText.includes('Awaiting statement') && $('toast').textContent === 'Put back.'");

            // ---- Change date closes with Esc, and with a click elsewhere
            String open = "[..." + press + "'Change date').click()", shown = "!!" + row + ".querySelector('input[type=date]')";
            page.eval(open);
            t.eq(true, page.eval(shown), "date box open");
            key(page, "Escape");
            t.eq(false, page.eval(shown), "Esc closes it");
            t.eq("Change date", page.eval("document.activeElement.textContent"), "back on its link");
            page.eval(open);
            page.eval(row + ".querySelector('input[type=date]').click()");
            t.eq(true, page.eval(shown), "a click inside keeps it");
            page.eval("$('pageTitle').click()");
            t.eq(false, page.eval(shown), "a click elsewhere closes it");
            for (String[] d : new String[][] {{"bell", "$('drawer').classList.contains('open')"}, {"gear", "$('settings').open"}, {"findOpen", "$('finder').open"}}) {
                page.eval("$('" + d[0] + "').click()");
                t.eq(true, page.eval(d[1]), d[0] + " opens");
                key(page, "Escape");
                t.eq(false, page.eval(d[1]), "Esc closes " + d[0]);
            }

            // ---- groceries: other shops apart, and a misread bill easy to put right
            tab(page, "groceries");
            t.yes(page.eval("$('items').innerText").toString().contains("Oat milk"), "a grocer's receipt file");
            t.yes(!page.eval("$('items').textContent").toString().matches("(?s).*(Atlas|Monitor|Kettle).*"), "no other shops among groceries");
            t.eq("From other shops, not groceries (3)", page.eval("$('otherItemsTitle').textContent"), "they are listed apart");
            String tesco = "$('groceries').rows[0]", in = "[..." + tesco + ".querySelectorAll('button')].find(b => b.textContent === ";
            page.eval("(() => { const g = latest.groceries[0]; g.items[0].pence += 1250; g.items[1].pence = 0; g.items[2].name = '~| 0£ 4'; renderExtras(latest); })()");
            String check = page.eval(tesco + ".innerText").toString();
            t.yes(check.contains("Items come to £7.30 more than the payment") && check.contains("1 item has no price") && check.contains("1 name looks misread"), "a misread bill stands out: " + check);
            page.eval(in + "'Review items').click()");
            t.eq(2L, page.eval(tesco + ".querySelectorAll('.line.flag').length"), "the doubtful lines are marked");
            t.yes(page.eval(tesco + ".innerText").toString().contains("£7.30 too much"), "with a running total");
            page.eval(tesco + ".querySelector('[aria-label=\"Remove item\"]').click()");
            t.yes(!page.eval(tesco + ".innerText").toString().contains("too much"), "which follows the lines");
            page.eval(in + "'Cancel').click()");
            t.eq(0L, page.eval(tesco + ".querySelectorAll('.line').length"), "Cancel closes the editor");
            page.eval("window.confirm = () => false; " + in + "'Edit items').click(); " + in + "'Do not remember').click()");
            Thread.sleep(300);
            t.eq(4, ((List<?>) ((Map<?, ?>) ((List<?>) store.summary("2026-12").get("groceries")).get(0)).get("items")).size(), "asks before removing items");
            page.eval("window.confirm = () => true; " + in + "'Do not remember').click()");
            page.waitFor("$('groceries').rows[0].innerText.includes('items unknown')");

            // ---- every page at a laptop's, a tablet's and a phone's size
            String pictures = System.getProperty("layout.pictures");
            for (int[] size : new int[][] {{1280, 800}, {720, 800}, {375, 812}}) {
                page.call("Emulation.setDeviceMetricsOverride", Map.of("width", size[0], "height", size[1], "deviceScaleFactor", 1, "mobile", size[0] < 600));
                page.go(base);
                page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
                t.eq(true, page.eval("(() => { const b = document.querySelector('.brand'), r = b.getBoundingClientRect(); return b.scrollWidth <= b.clientWidth && r.left >= 0 && r.right <= innerWidth; })()"),
                        "the name is whole at " + size[0]);
                t.eq(true, page.eval("$('tabs').getBoundingClientRect().top >= document.querySelector('.brand').getBoundingClientRect().bottom"), "no page names beside it at " + size[0]);
                t.eq(true, page.eval("(() => { const r = $('findOpen').getBoundingClientRect(); return r.width >= 36 && r.right <= innerWidth && $('findOpen').getAttribute('aria-label') === 'Search or jump to'; })()"),
                        "search can be reached at " + size[0]);
                for (String tab : TABS) {
                    tab(page, tab);
                    String at = " on " + tab + " at " + size[0];
                    if (tab.equals("overview")) page.eval("document.querySelector('#overview').closest('details').open = true");
                    t.eq("", page.eval("""
                            [...document.querySelectorAll('.panel:not([hidden]) *, .topbar *')].filter(e => {
                              if (e.closest('.scroll, details:not([open]), .bars, svg')) return false;
                              const r = e.getBoundingClientRect(); return r.width > 0 && (r.right > innerWidth + 1 || r.left < -1); })
                              .slice(0, 3).map(e => e.tagName + '#' + e.id + '.' + e.className).join(', ')"""), "nothing runs off" + at);
                    t.eq(true, page.eval("document.documentElement.scrollWidth <= innerWidth"), "the page does not scroll sideways" + at);
                    t.eq(true, page.eval("(() => { const s = $('tabs').getBoundingClientRect(), r = document.querySelector('.tab[aria-selected=true]').getBoundingClientRect(); return r.left >= s.left - 1 && r.right <= s.right + 1; })()"),
                            "the chosen page's tab is in view" + at);
                    if (tab.equals("gifts"))
                        t.eq("", page.eval("[...document.querySelectorAll('#giftUnlinked button')].filter(b => b.offsetHeight > 44).map(b => b.textContent).join(', ')"), "buttons on one line" + at);
                    if (tab.equals("gifts"))
                        t.eq(1L, page.eval("new Set([...document.querySelectorAll('#giftUnlinked .row button')].map(b => b.offsetTop)).size"), "side by side" + at);
                    if (pictures != null) {
                        if (tab.equals("overview")) page.eval("$('overview').scrollIntoView({ block: 'center' })");
                        if (tab.equals("gifts")) page.eval("$('giftUnlinkedBox').scrollIntoView({ block: 'center' })");
                        Files.write(Path.of(pictures, size[0] + "-" + tab + ".png"), java.util.Base64.getDecoder().decode((String) page.call("Page.captureScreenshot", Map.of("format", "png")).get("data")));
                        page.eval("scrollTo(0, 0)");
                    }
                }
            }
            page.call("Emulation.clearDeviceMetricsOverride", Map.of());
            t.eq(List.of(), page.errors, "no browser errors at any size");
        } finally {
            server.stop(0);
        }
    }

    private static void tab(Cdp page, String name) throws Exception {
        page.eval("document.querySelector('.tab[data-tab=\"" + name + "\"]').click()");
    }

    private static void key(Cdp page, String key) throws Exception {
        for (String type : List.of("keyDown", "keyUp"))
            page.call("Input.dispatchKeyEvent", Map.of("type", type, "key", key, "code", key, "windowsVirtualKeyCode", 27));
    }

    static final List<String> TABS = List.of("overview", "spending", "transactions", "groceries", "gifts", "trips", "goals",
            "insights", "import");

    static void run(TestKit t, Cdp page, String base) throws Exception {
        page.go(base);
        page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
        t.eq("2026-11", page.eval("$('month').value"), "latest month chosen");
        t.eq("Overview", page.eval("$('pageTitle').textContent"), "opens on the overview");

        // ---- every tab shows its own page, with nothing broken in it
        for (String tab : TABS) {
            page.eval("document.querySelector('.tab[data-tab=\"" + tab + "\"]').click()");
            t.eq("#/" + tab, page.eval("location.hash"), "address follows the tab: " + tab);
            t.eq(1L, page.eval("[...document.querySelectorAll('.panel')].filter(p => !p.hidden).length"),
                    "one page shown: " + tab);
            t.eq(tab, page.eval("document.querySelector('.panel:not([hidden])').dataset.panel"), "right page: " + tab);
            t.eq("true", page.eval("document.querySelector('.tab[data-tab=\"" + tab + "\"]').getAttribute('aria-selected')"),
                    "tab marked as selected: " + tab);
            Object junk = page.eval("(document.querySelector('.panel:not([hidden])').innerText.match("
                    + "/\\b(undefined|NaN|null)\\b|\\[object Object\\]|£-|Infinity/g) || []).join(', ')");
            t.eq("", junk, "no broken values on " + tab);
            t.eq(0L, page.eval("[...document.querySelectorAll('.panel:not([hidden]) table')].filter(table => "
                    + "[...table.rows].some(r => r.cells.length === 0)).length"), "no empty table rows on " + tab);
        }

        // ---- the address opens the page it names, also after a reload
        page.go(base + "#/goals");
        page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
        t.eq("goals", page.eval("document.querySelector('.panel:not([hidden])').dataset.panel"), "deep link opens Goals");
        page.eval("location.hash = '#/nonsense'");
        page.waitFor("location.hash === '#/overview'");
        t.eq("Overview", page.eval("$('pageTitle').textContent"), "unknown address falls back to the overview");

        // ---- month arrows
        page.eval("$('prevMonth').click()");
        page.waitFor("$('month').value === '2026-10' && $('monthTitle').textContent.includes('October')");
        t.eq("2026-10", page.eval("$('month').value"), "previous month");
        page.eval("$('prevMonth').click()");
        t.eq("2026-10", page.eval("$('month').value"), "no month before the first");
        page.eval("$('nextMonth').click()");
        page.waitFor("$('month').value === '2026-11' && $('monthTitle').textContent.includes('November')");
        t.eq("2026-11", page.eval("$('month').value"), "back to the latest month");

        // ---- theme switch is remembered
        Object before = page.eval("getComputedStyle(document.body).backgroundColor");
        page.eval("$('theme').click()");
        Object after = page.eval("getComputedStyle(document.body).backgroundColor");
        t.yes(!Objects.equals(before, after), "theme changes the colours");
        Object theme = page.eval("document.documentElement.dataset.theme");
        page.go(base);
        page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
        t.eq(theme, page.eval("document.documentElement.dataset.theme"), "theme remembered after reload");

        // ---- transactions: search, filters, change a category
        page.eval("document.querySelector('.tab[data-tab=\"transactions\"]').click()");
        t.eq(5L, page.eval("$('transactions').querySelectorAll('tr[data-id]').length"), "five payments listed");
        page.eval("$('txnSearch').value = 'tesco'; $('txnSearch').dispatchEvent(new Event('input'))");
        page.waitFor("$('txnSummary').textContent.startsWith('2 payments found, in all dates')");
        t.eq(2L, page.eval("$('transactions').querySelectorAll('tr[data-id]').length"), "last month's is found too");
        page.eval("$('txnSearch').value = '£30'; $('txnSearch').dispatchEvent(new Event('input'))");
        t.eq(1L, page.eval("$('transactions').querySelectorAll('tr[data-id]').length"), "found by its amount");
        page.eval("$('txnSearch').value = 'zzzz'; $('txnSearch').dispatchEvent(new Event('input'))");
        t.eq("No payments match the search.", page.eval("$('transactions').innerText.trim()"), "nothing found says so");
        page.eval("$('txnSearch').value = ''; $('txnSearch').dispatchEvent(new Event('input'))");
        page.eval("""
                (() => { const box = document.querySelector('[aria-label="Category for COFFEE HOUSE LONDON"]');
                  $('similar').checked = false; box.focus(); box.value = 'Eating out'; box.dispatchEvent(new Event('change')); })()""");
        page.waitFor("$('changed').textContent.startsWith('Saved as Eating out')");
        t.eq("Eating out", page.eval("document.querySelector('[aria-label=\"Category for COFFEE HOUSE LONDON\"]').value"),
                "category changed from the list");
        page.waitFor("$('toast').textContent.startsWith('Moved to Eating out')");
        String coffee = "document.querySelector('[aria-label=\"Category for COFFEE HOUSE LONDON\"]').value";
        page.eval("document.querySelector('#toast button').click()");
        page.waitFor(coffee + " !== 'Eating out' && $('toast').textContent === 'Put back.'");
        t.yes(true, "undo puts a category back");

        // ---- kinds of payment, a header for each day, and picking several
        t.eq(5L, page.eval("$('transactions').querySelectorAll('tr.day').length"), "a header for each day");
        page.eval("document.querySelector('[data-kind=credits]').click()");
        t.eq(1L, page.eval("$('transactions').querySelectorAll('tr[data-id]').length"), "credits only");
        page.eval("document.querySelector('[data-kind=debits]').click()");
        t.eq(4L, page.eval("$('transactions').querySelectorAll('tr[data-id]').length"), "debits only");
        page.eval("latest.transactions[0].keep = latest.transactions[0].category; latest.transactions[0].category = 'Savings'; document.querySelector('[data-kind=savings]').click()");
        t.eq(1L, page.eval("$('transactions').querySelectorAll('tr[data-id]').length"), "savings are listed on their own");
        t.eq(1L, page.eval("$('transactions').querySelectorAll('td.saving, td .saving').length"), "savings have their own colour");
        t.yes(page.eval("$('txnSummary').textContent").toString().contains("savings"), "savings are added up apart from money in and out");
        page.eval("latest.transactions[0].category = latest.transactions[0].keep; document.querySelector('[data-kind=debits]').click()");
        page.eval("""
                (() => { const click = (i, shiftKey) => document.querySelectorAll('#transactions tr[data-id] input[type=checkbox]')[i]
                    .dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, shiftKey }));
                  click(0, false); click(2, true); })()""");
        t.eq(3L, page.eval("$('transactions').querySelectorAll('tr.picked').length"), "shift+click picks the run between");
        t.eq(3L, page.eval("$('transactions').querySelectorAll('input[type=checkbox]:checked').length"), "picked rows are ticked");
        t.yes(page.eval("$('bulkText').textContent").toString().startsWith("3 selected"), "selection bar counts them");
        Object categories = page.eval("latest.transactions.map(t => t.id + t.category).sort().join()");
        page.eval("$('bulkCategory').value = 'Shopping'; $('bulkApply').click()");
        page.waitFor("$('toast').textContent.includes('moved to Shopping')");
        t.eq(3L, page.eval("latest.transactions.filter(t => t.category === 'Shopping').length"), "picked payments moved");
        t.eq(true, page.eval("$('bulk').hidden"), "selection bar closes");
        page.eval("document.querySelector('#toast button').click()");
        page.waitFor("$('toast').textContent === 'Put back.'");
        t.eq(categories, page.eval("latest.transactions.map(t => t.id + t.category).sort().join()"), "undo puts them all back");
        page.eval("document.querySelector('[data-kind=all]').click()");

        // ---- a finger's swipe to the right picks a payment
        page.eval("""
                (() => { const line = document.querySelector('#transactions tr[data-id]');
                  const send = (type, x) => line.cells[1].dispatchEvent(new PointerEvent(type, { bubbles: true, pointerType: 'touch', clientX: x, clientY: 300 }));
                  send('pointerdown', 100); send('pointermove', 160); send('pointermove', 220); send('pointerup', 220); })()""");
        t.eq(1L, page.eval("$('transactions').querySelectorAll('tr.picked').length"), "a swipe picks a payment");
        page.eval("dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
        t.eq(true, page.eval("$('bulk').hidden"), "Escape clears the selection");

        // ---- the eye hides every amount on every page, and is remembered
        page.eval("$('eye').click()");
        page.waitFor("!document.body.classList.contains('hiding') && $('kpis').innerText.includes('••••••')");
        t.eq("", page.eval("(document.querySelector('main').textContent.match(/£[\\d,]*\\d\\.\\d\\d/g) || []).join(' ')"), "no amount left on any page");
        page.go(base);
        page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
        t.yes(page.eval("$('kpis').innerText").toString().contains("••••••"), "still hidden after a reload");
        page.eval("$('eye').click()");
        page.waitFor("$('kpis').innerText.includes('£2,500.00')");
        t.yes(true, "amounts shown again");

        // ---- Ctrl+K, the bell and the gear
        page.eval("dispatchEvent(new KeyboardEvent('keydown', { key: 'k', ctrlKey: true, cancelable: true }))");
        t.eq(true, page.eval("$('finder').open"), "Ctrl+K opens the command box");
        page.eval("$('findText').value = 'goals'; $('findText').oninput(); $('findText').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }))");
        t.eq("#/goals", page.eval("location.hash"), "Enter goes to the page found");
        t.eq(false, page.eval("$('finder').open"), "and closes the box");
        page.eval("$('bell').click()");
        t.eq(true, page.eval("$('drawer').classList.contains('open') && $('notices').children.length > 0"), "the bell opens its drawer");
        page.eval("$('readAll').click()");
        t.eq(true, page.eval("$('bellCount').hidden"), "mark all read clears the count");
        page.eval("$('drawerClose').click(); $('gear').click()");
        t.eq(true, page.eval("$('settings').open"), "the gear opens settings");
        t.eq("local,true", page.eval("(async () => { await showModels(); return $('modelProvider').value + ',' + $('cloudBox').hidden; })()"), "the model on this laptop unless you choose otherwise");
        t.eq("false,,password", page.eval("(async () => { $('modelProvider').value = 'openai'; await showProvider(); $('modelKeySave').click(); return $('cloudBox').hidden + ',' + $('modelKey').value + ',' + $('modelKey').type; })()"), "a cloud model shows its warning and key box");
        t.eq("false,false,false", page.eval("$('modelBills').checked + ',' + $('modelQuestions').checked + ',' + $('modelLayouts').checked"), "and may do nothing until you tick it");
        t.eq("Paste your key first.", page.eval("$('modelResult').textContent"), "an empty key says so");
        t.eq("Save your OpenAI key first.", page.eval("(async () => { $('modelSave').click(); await new Promise(r => setTimeout(r, 400)); return $('modelResult').textContent; })()"), "no cloud model without a key");
        page.eval("$('settingsClose').click()");

        // ---- files dropped anywhere
        page.eval("""
                (() => { const dt = new DataTransfer(); dt.items.add(new File(['not a pdf'], 'dropped.pdf', { type: 'application/pdf' }));
                  dispatchEvent(new DragEvent('dragenter', { dataTransfer: dt, cancelable: true }));
                  window.zoneShown = !$('dropZone').hidden;
                  dispatchEvent(new DragEvent('drop', { dataTransfer: dt, cancelable: true })); })()""");
        t.eq(true, page.eval("zoneShown && $('dropZone').hidden"), "the drop area shows, then goes");
        page.waitFor("$('statementResults').innerText.includes('FAILED')");
        t.yes(page.eval("$('statementResults').innerText").toString().contains("dropped.pdf"), "a dropped statement is read and reported");

        // ---- a statement from a bank not seen before
        page.eval("window.sent = Uint8Array.from(atob('" + java.util.Base64.getEncoder().encodeToString(LayoutTest.pdf(LayoutTest.COLUMNS, null)) + "'), c => c.charCodeAt(0));"
                + "window.give = () => { const dt = new DataTransfer(); dt.items.add(new File([sent], 'new-bank.pdf', { type: 'application/pdf' }));"
                + "$('statements').files = dt.files; $('importStatements').click(); }; give()");
        page.waitFor("$('layoutDialog').open");
        t.yes(page.eval("$('layoutDialog').innerText").toString().contains("4 payments") && page.eval("$('layoutSample').innerText").toString().contains("CORNER SHOP LONDON"),
                "a new kind of statement is shown first");
        t.eq("Madeupsociety false", page.eval("$('layoutAccount').value + ' ' + !!$('layoutBalances').offsetHeight"), "with a name suggested, and no balances to type");
        if (System.getProperty("dialog.picture") != null)
            Files.write(java.nio.file.Path.of(System.getProperty("dialog.picture")),
                    java.util.Base64.getDecoder().decode((String) page.call("Page.captureScreenshot", java.util.Map.of("format", "png")).get("data")));
        page.eval("$('layoutAccount').value = 'Example savings'; $('layoutOk').click()");
        page.waitFor("$('statementResults').innerText.includes('added 4 new')");
        page.waitFor("$('layouts').innerText.includes('Example savings')");
        t.eq("false true", page.eval("$('potMore').open + ' ' + $('potRemove').hidden"), "a starting amount for savings is optional and out of the way");
        page.eval("$('potAmount').value = '1234.50'; $('potForm').requestSubmit()");
        page.waitFor("$('potStart').textContent.includes('1,234.50')");
        t.yes(page.eval("$('potNow').textContent").toString().contains("1,234.50"), "it counts in what is saved now");
        page.eval("$('potRemove').click()");
        page.waitFor("$('potRemove').hidden");
        t.eq(0L, page.eval("latest.savingsPot.start"), "and can be removed");
        page.eval("window.confirm = () => true; [...$('statementResults').querySelectorAll('button')].find(b => b.textContent === 'Undo').click()");
        page.waitFor("$('statementResults').innerText.includes('UNDONE')");
        page.waitFor("!$('statements').files.length && !$('importStatements').disabled");
        page.eval("[...$('layouts').querySelectorAll('button')].find(b => b.textContent === 'Forget').click()");
        page.waitFor("$('layoutsSection').hidden");
        t.yes(true, "imported, undone and forgotten");

        // ---- budgets
        page.eval("document.querySelector('.tab[data-tab=\"spending\"]').click()");
        page.eval("$('budgetAmount').value = ''; $('budget').click()");
        t.eq("Enter a budget amount.", page.eval("$('toast').textContent"), "budget needs an amount");
        t.yes(page.eval("$('toast').className").toString().contains("error"), "shown as an error");
        page.eval("$('budgetCategory').value = 'Groceries'; $('budgetAmount').value = '200'; $('budget').click()");
        page.waitFor("$('toast').textContent.startsWith('Budget for Groceries')");
        page.waitFor("$('goals').innerText.includes('£200.00')");
        t.yes(page.eval("$('goals').innerText").toString().contains("£45.20 of £200.00"), "budget progress on the overview");
        t.yes(page.eval("$('goals').textContent").toString().contains("On pace · £154.80 under"), "a past month's pace counts in full");

        // ---- a trip: added, a payment put on it from Transactions, and split between two things
        page.eval("document.querySelector('.tab[data-tab=\"trips\"]').click()");
        page.eval("$('tripName').value = 'Rome 2026'; $('tripFirst').value = '2026-11-02'; $('tripLast').value = '2026-11-01'; $('tripBudget').value = '100'; $('tripForm').requestSubmit()");
        page.waitFor("$('tripStatus').textContent.includes('last day is before')");
        page.eval("$('tripFirst').value = '2026-10-01'; $('tripLast').value = '2026-10-02'; $('limit-hotel').value = '10'; $('tripForm').requestSubmit()");
        page.waitFor("$('trips').innerText.includes('Rome 2026')");
        t.yes(page.eval("$('trips').innerText").toString().contains("£100.00 left of £100.00"), "its budget is shown");
        page.eval("document.querySelector('.tab[data-tab=\"transactions\"]').click()");
        String on = "[...document.querySelectorAll('#transactions select')].find(s => s.getAttribute('aria-label').startsWith('Trip for'))";
        page.eval("(() => { const s = " + on + "; s.selectedIndex = 1; s.dispatchEvent(new Event('change')); })()");
        page.waitFor("trips.trips[0].payments.length === 1");
        page.eval("document.querySelector('.tab[data-tab=\"trips\"]').click(); document.querySelector('#trips details').open = true");
        page.eval("(() => { const s = document.querySelector('#trips details select'); s.value = 'split'; s.dispatchEvent(new Event('change')); })()");
        page.eval("(() => { const f = document.querySelector('#trips details form'); f.querySelector('input').value = '1.00'; f.requestSubmit(); })()");
        page.waitFor("trips.trips[0].payments[0].kind.startsWith('hotel:100,flights:')");
        t.eq(100L, page.eval("trips.trips[0].kinds.find(k => k.key === 'hotel').pence"), "one booking for two things");
        page.waitFor("$('trips').innerText.includes('HOTELS') || $('trips').innerText.includes('Hotels')");
        page.eval("[...document.querySelectorAll('#trips details button')].find(b => b.textContent === 'Take off').click()");
        page.waitFor("trips.trips[0].payments.length === 0");
        t.yes(true, "and taken off again");

        // ---- a refund: matched by itself, said not to be one, then chosen by hand
        page.eval("call('/api/import?' + new URLSearchParams({ account: 'Monzo', flip: false, file: 'refund.csv' }), { method: 'POST', body: 'Date,Description,Amount\\n03/11/2026,STREAMCO.COM IRL,-90.00\\n08/11/2026,STREAMCO.COM IRL,90.00\\n' }).then(() => load(''))");
        page.waitFor("(latest?.refunds || []).length === 1");
        page.eval("document.querySelector('.tab[data-tab=\"transactions\"]').click(); $('txnSearch').value = 'refunded'; $('txnSearch').dispatchEvent(new Event('input'))");
        page.waitFor("$('transactions').innerText.includes('£90.00 refunded') && $('transactions').innerText.includes('Refund of the payment')");
        t.yes(page.eval("$('transactions').innerText").toString().contains("not counted"), "both halves say so");
        page.eval("[...document.querySelectorAll('#transactions button')].find(b => b.textContent === 'Not a refund').click()");
        page.waitFor("latest.refunds.length === 0");
        page.eval("$('txnSearch').value = 'streamco'; $('txnSearch').dispatchEvent(new Event('input'))");
        page.waitFor("[...document.querySelectorAll('#transactions button')].some(b => b.textContent === 'Refunded?')");
        page.eval("[...document.querySelectorAll('#transactions button')].find(b => b.textContent === 'Refunded?').click()");
        page.waitFor("document.querySelector('#transactions select[aria-label=\"The money that came back\"]')");
        page.eval("[...document.querySelectorAll('#transactions button')].find(b => b.textContent === 'Save').click()");
        page.waitFor("latest.refunds.length === 1 && latest.refunds[0].byYou");
        t.yes(true, "chosen by hand");
        page.eval("$('txnSearch').value = ''; $('txnSearch').dispatchEvent(new Event('input'))");

        // ---- import a CSV through the file box
        page.eval("document.querySelector('.tab[data-tab=\"import\"]').click()");
        page.eval("$('file').value = ''; $('import').click()");
        t.eq("Choose a CSV file first.", page.eval("$('toast').textContent"), "import needs a file");
        page.eval("""
                (() => { const dt = new DataTransfer();
                  dt.items.add(new File(['Date,Description,Amount\\n20/11/2026,LOCAL BAKERY,-4.10\\n'], 'more.csv', { type: 'text/csv' }));
                  $('file').files = dt.files; $('account').value = 'Monzo'; $('import').click(); })()""");
        page.waitFor("$('status').textContent.includes('added 1 new')");
        t.eq("more.csv: read 1 rows, added 1 new.", page.eval("$('status').textContent"), "import result shown");
        page.waitFor("$('imports').innerText.includes('more.csv')");
        t.yes(true, "import listed");

        // ---- a question, answered by the stand-in model
        page.eval("document.querySelector('.tab[data-tab=\"insights\"]').click()");
        page.eval("$('question').value = 'Groceries in November?'; $('ask').requestSubmit()");
        page.waitFor("!$('answer').innerText.includes('Thinking')");
        t.yes(page.eval("$('answer').innerText").toString().contains("£45.20"), "answer shows the grocery total: "
                + page.eval("$('answer').innerText"));
        page.eval("$('review').click()");
        page.waitFor("!$('review').disabled && $('advice').innerText.length > 0 && !$('advice').innerText.includes('Reviewing')");
        t.yes(page.eval("$('advice').innerText").toString().contains("Review of 2026-11"), "review shown: "
                + page.eval("$('advice').innerText"));

        // ---- groceries: pasted receipt that is not a receipt
        page.eval("document.querySelector('.tab[data-tab=\"groceries\"]').click()");
        page.eval("$('billResult').replaceChildren(); $('receiptText').value = 'hello'; $('readText').click()");
        page.waitFor("$('billResult').innerText.length > 0");
        t.yes((page.eval("$('toast').textContent") + " " + page.eval("$('billResult').innerText")).contains("No receipt could be read"),
                "non-receipt text explained");

        // ---- everything labelled for screen readers
        t.eq("", page.eval("""
                [...document.querySelectorAll('input, select, textarea')].filter(e => e.type !== 'hidden'
                  && !e.getAttribute('aria-label') && !e.closest('label') && !(e.id && document.querySelector('label[for="' + e.id + '"]')))
                  .map(e => e.id || e.outerHTML.slice(0, 60)).join(', ')"""), "every field has a label");
        t.eq("", page.eval("""
                [...document.querySelectorAll('button')].filter(b => !b.textContent.trim() && !b.getAttribute('aria-label'))
                  .map(b => b.id || b.outerHTML.slice(0, 60)).join(', ')"""), "every button has a name");

        // ---- a phone-sized window: nothing wider than the screen
        page.call("Emulation.setDeviceMetricsOverride", Map.of("width", 390, "height", 844, "deviceScaleFactor", 2, "mobile", true));
        page.go(base);
        page.waitFor("document.querySelectorAll('#kpis > *').length > 0");
        for (String tab : TABS) {
            page.eval("document.querySelector('.tab[data-tab=\"" + tab + "\"]').click()");
            t.eq("", page.eval("""
                    [...document.querySelectorAll('.panel:not([hidden]) *')].filter(e => {
                      if (e.closest('.scroll, details:not([open])')) return false;
                      const r = e.getBoundingClientRect(); return r.width > 0 && r.right > innerWidth + 2; })
                      .slice(0, 3).map(e => e.tagName + '#' + e.id + '.' + e.className).join(', ')"""),
                    "nothing runs off a phone screen on " + tab);
            if (tab.equals("transactions"))
                t.eq(true, page.eval("$('transactions').parentElement.scrollWidth <= $('transactions').parentElement.clientWidth + 1"),
                        "payments fit a phone screen without scrolling sideways");
        }
        page.call("Emulation.clearDeviceMetricsOverride", Map.of());

        // ---- no errors in the browser's console the whole time
        t.eq(List.of(), page.errors, "no browser errors");
    }

    static Path findEdge() {
        for (String root : new String[] {System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles")}) {
            if (root == null) continue;
            Path p = Path.of(root, "Microsoft", "Edge", "Application", "msedge.exe");
            if (Files.exists(p)) return p;
        }
        return null;
    }

    /** A minimal client for the browser's debugging connection (the Chrome DevTools Protocol). */
    static final class Cdp implements WebSocket.Listener, AutoCloseable {
        final List<String> errors = Collections.synchronizedList(new ArrayList<>());
        private final Map<Long, CompletableFuture<Map<String, Object>>> waiting = new ConcurrentHashMap<>();
        private final AtomicLong ids = new AtomicLong();
        private final StringBuilder partial = new StringBuilder();
        private WebSocket socket;

        static Cdp open(Path profile) throws Exception {
            Path portFile = profile.resolve("DevToolsActivePort");
            for (int i = 0; i < 200 && !Files.exists(portFile); i++) Thread.sleep(100);
            String port = Files.readAllLines(portFile).get(0).strip();
            HttpClient http = HttpClient.newHttpClient();
            String url = null;
            for (int i = 0; i < 50 && url == null; i++) {
                String json = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json/list")).build(),
                        HttpResponse.BodyHandlers.ofString()).body();
                for (Map<String, Object> target : list(Json.parse(json)))
                    if ("page".equals(target.get("type"))) url = (String) target.get("webSocketDebuggerUrl");
                if (url == null) Thread.sleep(100);
            }
            Cdp cdp = new Cdp();
            cdp.socket = http.newWebSocketBuilder().buildAsync(URI.create(url), cdp).get(10, TimeUnit.SECONDS);
            cdp.call("Runtime.enable", Map.of());
            cdp.call("Log.enable", Map.of());
            cdp.call("Page.enable", Map.of());
            return cdp;
        }

        Map<String, Object> call(String method, Map<String, Object> params) throws Exception {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> reply = new CompletableFuture<>();
            waiting.put(id, reply);
            socket.sendText(Json.write(Map.of("id", id, "method", method, "params", params)), true).join();
            Map<String, Object> r = reply.get(30, TimeUnit.SECONDS);
            if (r.get("error") != null) throw new IOException(method + ": " + r.get("error"));
            return map(r.get("result"));
        }

        /** Runs script in the page, waiting for a promise, and gives back its value. */
        Object eval(String script) throws Exception {
            Map<String, Object> r = call("Runtime.evaluate", Map.of("expression", script, "awaitPromise", true,
                    "returnByValue", true, "userGesture", true));
            if (r.get("exceptionDetails") != null)
                throw new IOException("script failed: " + script + "\n" + r.get("exceptionDetails"));
            Object value = map(r.get("result")).get("value");
            return value instanceof Double d && d == Math.rint(d) ? (Object) d.longValue() : value;
        }

        void go(String url) throws Exception {
            // Always a fresh load, even when only the part after # differs; the mark is gone once it has happened.
            eval("window.oldPage = true");
            call("Page.navigate", Map.of("url", "about:blank"));
            waitFor("!window.oldPage");
            call("Page.navigate", Map.of("url", url));
            waitFor("document.readyState === 'complete' && location.href.startsWith(" + Json.write(url) + ")");
        }

        void waitFor(String condition) throws Exception {
            long end = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (System.nanoTime() < end) {
                try {
                    if (Boolean.TRUE.equals(eval("!!(" + condition + ")"))) return;
                } catch (IOException e) {
                    // the page may be between loads
                }
                Thread.sleep(50);
            }
            String where = "?";
            try { where = eval("location.href + ' ' + document.readyState + ' ' + document.title").toString(); } catch (IOException e) { where = e.getMessage(); }
            throw new IOException("timed out waiting for: " + condition + " (page: " + where + ")");
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                Map<String, Object> message = map(Json.parse(partial.toString()));
                partial.setLength(0);
                if (message.get("id") instanceof Long id) {
                    CompletableFuture<Map<String, Object>> f = waiting.remove(id);
                    if (f != null) f.complete(message);
                } else note(message);
            }
            ws.request(1);
            return null;
        }

        private void note(Map<String, Object> event) {
            Map<String, Object> p = map(event.get("params"));
            switch (String.valueOf(event.get("method"))) {
                case "Runtime.exceptionThrown" -> errors.add("exception: " + map(p.get("exceptionDetails")));
                case "Runtime.consoleAPICalled" -> {
                    if ("error".equals(p.get("type"))) errors.add("console: " + p.get("args"));
                }
                case "Log.entryAdded" -> {
                    Map<String, Object> entry = map(p.get("entry"));
                    // A 400 reply is how the server explains a mistake; the page shows it, so it is not a fault.
                    String text = String.valueOf(entry.get("text"));
                    if ("error".equals(entry.get("level")) && !text.contains("status of 400"))
                        errors.add("log: " + text + " " + entry.get("url"));
                }
                default -> { }
            }
        }

        @Override
        public void close() {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
        }
    }
}
