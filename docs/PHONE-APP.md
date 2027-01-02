# Phone app (Android)

[← Back to README](../README.md)

The phone app works on its own, with its own encrypted database. You can import statements and bills
on the phone, add cash payments, and see the same charts and budgets. It can also sync with the laptop
app over your home Wi-Fi. There is no iPhone version.

## What you need

- **Android Studio** (it includes the Android SDK and the Java it needs to build).
- An **Android phone with Android 9 or later**, with fingerprint, face or at least a screen lock.
- A USB cable, with **USB debugging** turned on on the phone (Settings → About phone → tap **Build
  number** seven times, then Settings → System → Developer options → USB debugging).

## Build

1. Open the `android` folder in Android Studio once. It downloads what it needs and writes
   `android\local.properties` with your SDK's location. That file is personal and git ignores it.
2. Build from a terminal:

```powershell
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
cd android
.\gradlew.bat assembleRelease
```

The app is written to `android\app\build\outputs\apk\release\app-release.apk`.

### Signing

Android only installs an update over an app signed with the **same key**.

- **No key of your own:** the release build is signed with Android Studio's debug key. That is fine for
  your own phone, but the debug key is different on every computer.
- **Your own key** (recommended if you keep using the app): create it once, outside the project:

```powershell
$dir = "$env:USERPROFILE\.money-tracker-signing"
New-Item -ItemType Directory -Force $dir | Out-Null
& "$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -keystore "$dir\release.p12" `
    -storetype PKCS12 -alias moneytracker -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Money tracker"
```

Then put the password you chose in `%USERPROFILE%\.money-tracker-signing\password.txt`. The build uses
the key automatically when it finds it. **Back up that folder privately.** If you lose it, updates can't
be installed over the app, and you would have to uninstall it (which erases its data) and start again.
Never commit it: `.gitignore` leaves out `*.p12`, and `scripts\check-private-data.ps1` warns about it.

## Install

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r android\app\build\outputs\apk\release\app-release.apk
```

`-r` keeps the app's data when updating.

## First start

1. Choose a **PIN** of 6 to 12 digits. Then turn on fingerprint or face if you like.
2. The app starts on **Stats** (Spending, Budget and Gift cards). Use the bottom tabs for Transactions, Accounts and Ask; Settings is behind the gear.

The security details are in [SECURITY.md](SECURITY.md#phone-app).

## Using the app

- **Any screen:** the app fits small and large phones, tablets, a phone on its side, and Android's larger text sizes.
  Where a button is tight it uses a shorter word (**Recurring** becomes **Repeat**).
- **PDF bills:** Accounts, then **Bill PDFs**. Invoices and order confirmations from any shop are read on the phone:
  the shop, the day of purchase, each product and its price. A scanned PDF is read like a photo, and a locked one
  asks for its password. An order page with a grand total uses that, and its items must add up to it; otherwise the
  bill waits to be checked.
- **Order screenshots:** a screenshot of an order in a shop's app or website works like a bill photo. The app takes the
  date beside "Purchased" or "Ordered", not the delivery or return date, so include that line in the screenshot.
- **Moving to a new phone:** Settings, then **Back up everything**. Choose a backup password, then pick **Drive** (or
  any other place) in Android's save screen. On the new phone, install the app, tap **Restore a backup** on the first
  screen, pick the file from Drive, type its password and choose a new PIN. Nobody can reset the backup password.
- **What a figure is made of:** on **Stats**, tap any category to list its payments. Under **Accounts**, tap an account to
  scroll through all its payments of the month, and use the arrows for other months. Under **Budget**, tap a budget
  for its payments or to change it. Tap a payment to open it.
- **The + button** steps aside while you scroll down, so it covers no amounts. Pull the page down a little to bring it back.
- **Getting about:** swipe sideways, or use the bar at the bottom, for Stats, Transactions, Accounts and Ask. Settings is
  behind the gear at the top.
- **PIN:** the app opens on the last digit, with no OK to press. Only choosing a new PIN needs a button.
- **The eye** at the top hides every amount as dots until you tap it again. Text you share still has its amounts.
- **The bell** lists imports, bills, syncs and budgets gone over since you unlocked. It is kept in memory only and
  empties when the app locks.
- **Light or dark:** Settings → **Look** follows the phone, or keeps it light or dark. On Android 12 and later,
  **Colours from your wallpaper** uses your phone's own colours in place of the app's navy and silver.
- **Adding quickly:** tap a recent payee to fill it in with its usual category, or type "450 Dinner" as the payee to
  fill the amount too. Shops you have paid before drop down as you type. The keypad does sums with + - × ÷.
- **Searching:** the magnifying glass on Transactions looks through every payment, whatever its date, by payee, category,
  account, note, order date or amount.
- **Payments with no category:** when there are any, **Stats** shows how many below the chart. Tap it for a list by payee,
  choose a category and save. Only the payments listed are filed, unless you switch on
  **Do the same for new payments to them**.
- **Backup reminder:** Stats suggests a backup when the last one is over a month old. The ✕ puts it off for two weeks.
- **Finding payments:** **All**, **Debits**, **Credits** and **Recurring** narrow the list. Pull down to sync.
- **Swiping a payment:** right shows a **Copy** button (to copy it to today); left shows **Delete** for one you added
  on the phone. Nothing happens until you tap the button and say yes, and both can be undone. Tap
  its icon to change its category. Swipe the heading, or use the arrows, for another day, week or month. The day view skips days without payments.
- **Gift cards** work with or without a laptop: name a card, say what it is worth, mark it as used up, or choose which card paid.
- **Choosing a PIN:** ones that are guessed first, such as 123456 or 121212, are refused.
- **Brought forward** is the money in your bank accounts less what you owe on credit cards. Bank accounts count from 0,
  or from the opening balance their statement prints. A credit card's balance is what you owe: buying adds to it,
  and repaying it only moves money. Its credit limit is never counted. If you owed something before the first
  statement you imported, open the card under **Accounts**, tap **Set amount owed**, and enter the New Balance
  printed on its latest statement.
- **Budget pace:** under Stats → **Budget**, the thin mark is where even spending would be today. Green is on pace,
  blue a little ahead, red over.
- **Trips:** the trips line on Stats shows what a holiday cost and what is left of its budget ([how it works](USING.md#7-trips)).
  When you type in a payment during a trip, the app asks whether it is part of it.
- **Picking payments:** on Transactions, press and hold a payment to pick it, then tap others to add them. The bar
  at the top can **Share** them as text, or **Delete** the ones you added on the phone (payments from statements stay).
  **Undo** appears for a few seconds after deleting.
- **Category rules:** in Settings, swipe a rule to the left, or tap its ✕, to remove it; **Undo** brings it back.

## Adding data on the phone

- **From another app's Share button:** in your email, browser or files app, press **Share** on a PDF, photo or CSV and
  choose **Money tracker**. After you unlock, it works out what the file is and reads it as if you had picked it under
  Accounts: a statement's payments agree with its balances, and a bill's products add up to its total. When neither (or
  both) can be shown, it asks you. Photos are read as bills, and a CSV asks which account it is from. No copy is kept.
- **Statements:** Accounts → import a statement PDF or bank CSV. It is read in memory and never saved. If the app can't read that bank's
  layout and you turned on *Work out new statements* in Settings, your cloud model is shown its outline, with every letter as
  x and every digit as 9. What it works out is kept, so the next one needs no model.
  Any bank's PDF works: the first from a new bank is shown to you to be named, and after that it is known
  ([how it is checked](USING.md#statement-pdfs-any-bank)). **Undo** beside the result takes out what the file added,
  until the next sync with your laptop. **Forget** under *Kinds of statement learned* makes it ask again.
- **Adding a transaction:** press **+** on Home or Stats, then **Take bill photo**, **Choose bill photos** or **Type it in**.
- **Cash payments:** **+**, then **Type it in**: type the amount on the keypad and choose a category.
- **Bills:** **+** → **Take bill photo**, or Accounts → **Take photo**, opens your camera app, or **Bill photos** picks up to 10 photos you
  already have. They are read on the phone with ML Kit (no internet) and never kept. Matching works as
  on the laptop: a bill with no bank payment yet is added as **"Awaiting statement"** and matched when
  the statement arrives. A bill paid by gift card is added straight away as a **"Gift card"** payment at its
  full value, waiting for you to choose its card (below). One paid part by gift card and part by bank card
  is one row, at what the bank card paid, with its gift card part noted and taken off your gift cards. A PDF
  may hold several bills: each is read, and invoices paid together are saved as one.
- **The shop's name** is read from the top of the bill, or from "Thank you for shopping at …". A company named only in the
  small print ("brought to you by …") is not taken for the shop. If the name, date or total cannot be read, the bill opens
  under **Check this bill**: type what is missing and press **Add to payments**.
- **Putting a bill right:** open its payment. **Change shop** corrects the name, until your bank's payment is matched (after
  that, the bank's name stays). **Change date** moves it, for example when the bill printed no year.
  Once your bank's payment is matched, the bank's date stays and **Change order date** corrects when it was ordered.
  If what the bill calls a card was a gift card, such as a one4all Visa, switch on **Paid by gift card** (or
  **The £… was a gift card too**, where a gift card already paid part): it stays one payment, counts as paid by gift
  card, and no longer waits for a bank statement. Both go to the laptop at the next sync, and the laptop has the same two.
- **Refunds:** money a shop gave back is matched to its payment by itself, and marked **Refund** and **Refunded** in the
  list. What came back counts neither as spending nor as income ([the rules](USING.md#refunds)). Open a payment and tap
  **This was refunded** to match one yourself, or **Not a refund** to undo it. Your choices sync with the laptop.
- **Gift cards:** Stats → **Gift cards** lists the gift cards your laptop keeps, as at the last sync, with
  what is left on each and what was bought with it. **Edit card** names a card and says what it
  is worth, beside what you paid; bills come off what it is worth.
  Buying a card is listed here, with its date, and not under **Transactions**; what you buy with it is listed
  there at its full value.
  **Mark old cards as used up** closes every card bought before a month you choose, and **Used up** closes one. Nothing is
  added to your spending. They move to the end of the list, where **Put back** undoes it.
  **Did a friend pay you back?** lists money you received that is exactly what one or more cards cost. **Yes, paid back** takes
  those cards off what you have left. When a friend sent more, for the card and something else, tap **Friend paid me** on the
  card and choose the payment: only the card's price is taken from it. **Not paid back** undoes it.
  Grocery cards and shopping & electronics cards are listed apart, and **Edit card** moves one to the other.
  At the top, all cards are totalled against everything paid by gift card, whichever card it was.
  Under **Card not known (optional)**, **Link** says which card paid a gift card payment (the
  shop's own card is suggested), and **Unlink** takes one off its card again. These changes are sent to
  the laptop at the next sync, which then works out what each purchase cost you from the card's price.
  New cards are added on the laptop, from its statements and gift card screenshots.
  **Not a gift card** turns a card back into a normal payment. To mark one, open the payment and switch on
  **This is a gift card**: only that payment changes, never others to the same person or shop. If a waiting
  payment was not paid by gift card, tap it and choose **Paid by bank card** or **Paid in cash**.

## Syncing with the laptop

1. On the laptop, start the phone link (keep it running only while you want it):

```powershell
powershell -ExecutionPolicy Bypass -File .\start.ps1 phone-link
```

   Or double-click **Phone link.cmd**. It prints the laptop's address, a certificate fingerprint and an
   8-digit pairing code.
2. On the phone: Settings → **Laptop**. It looks for the laptop on your Wi-Fi and fills in its address
   (check it, or type it in).
3. Check that the **certificate fingerprint** on the phone matches the laptop's, then type the **pairing
   code**.

After pairing, the phone syncs each time you unlock it while the link is running, or when you press
**Sync now**. UK and India sync separately, each with the same country on the laptop (a laptop older
than version 1.7 keeps one country only, so with it only the UK syncs). What syncs, and which side wins a conflict, is in
[HOW-IT-WORKS.md](HOW-IT-WORKS.md#phone-and-laptop-sync). Gift card names and links set on the phone go
with the sync, and the laptop sends its gift cards back.

**Sync by itself:** run `.\scripts\phone-link-autostart.ps1` once on the laptop. The link then starts at every
Windows login with no window, so the phone syncs each time you unlock it, with no **Sync now**. To pair
another phone, run `.\scripts\phone-link-autostart.ps1 -Remove`, pair with **Phone link.cmd**, close it, then run
`.\scripts\phone-link-autostart.ps1` again.

The phone link uses port **8443**, and the laptop must be on the same home network or on Tailscale.
When Windows asks whether Java may use the network, allow **private networks only**.

## Ask, and a cloud model

The **Ask** tab (the Android robot) answers questions such as "How much did I spend at Tesco this month?". It needs your
own key for Claude, OpenAI or Gemini, works without a laptop, and is off until you set it up:

1. Settings, then **Reading and answers**, then **Add an API key**. Choose the company, paste the key and press **Check key**.
   The light beside the model is red until a key is added, then green.
2. Drag the list to choose a model, or type part of its name. Reading bills needs one that can see pictures.
   For quick answers choose one of the company's quickest: names with Haiku, mini or Flash-Lite.
3. Turn on what it may do. Both start off, and each tells you what is sent and asks you to agree:
   - **Read unclear bills:** a bill the phone can't finish goes to that model instead of the paired laptop. Its answer is
     checked in the same way, and waits for you when the sums don't work out.
   - **Answer questions:** it looks up what it needs and answers on **Ask**.

The model never touches the app's data itself. It asks the app's own MCP server, which runs inside the app, offers only
tools that read, and refuses anything else. It cannot change payments, budgets or anything else. Statements are never sent.
Tap the microphone in the box to speak instead of typing, if your phone has voice typing. Google's own speech screen
listens, so the app has no microphone permission, but Google may process what you say. Check the words, then send.
The answer appears as it is written, with what is being looked up. Under it is how long the first words took: most of a
long wait is the model thinking about what to look up, so the app asks for the least thinking the model allows.
The model's thinking, when the service shares it, is folded away behind **Show thinking** above the answer.
**Report this answer** hides an answer and opens a short report for you to send. It holds your reason and the model's name,
never your question, the answer or your money.
While an answer is on its way, the send button is a stop button. Chats are saved in the app's locked database, the newest
50 for each country: **New chat** starts another, and the clock icon opens or deletes earlier ones. They are in the
encrypted backup file, but never in a laptop sync. In Settings, **Change model** needs no key again, and **Forget key**
turns it all off; your saved chats stay until you delete them.

If the service is overloaded, the app tries twice more, then says so: wait a few minutes, or choose another model.
The service may charge you; Settings shows this month's questions, bills and tokens. Read
[what is sent](DATA-HANDLING.md#if-you-turn-on-a-cloud-model) first. The key is not in backups, so add it again on a new phone.

## Changing the app

| To change | Look in |
|---|---|
| Colours and fonts | `ui/Theme.kt` |
| Logo | `android/icon/money-tracker-logo.png`, then make the launcher sizes into `res/drawable-*dpi/ic_launcher_foreground.png` (108 dp; only the middle 72 dp shows, so keep the ring and coin there) |
| Built-in categories and keyword rules | `core/Categories.kt`. Keep it the same as the laptop's `Categories.java` ([why](CONFIGURATION.md#categories-and-keyword-rules)) |
| Statement layouts | `core/Statements.kt`, `core/Csv.kt`; any other bank: `core/AnyStatement.kt`, kept the same as the laptop's `AnyStatement.java` |
| Bill reading and matching | `core/Bills.kt`, `data/BillReader.kt`, `data/Repository.kt` |
| Screens | `ui/` |
| App name and version | `app/build.gradle.kts` (`versionCode` must go up for each update) and `res/values` |
