# Using the app

[← Back to README](../README.md)

Open http://localhost:8420 after [starting the app](INSTALL.md#4-start-it). The pages are listed on
the left (along the top on a narrow window): **Overview, Spending, Transactions, Groceries, Gift
cards, Trips, Goals & net worth, Insights** and **Import**. The month chosen at the top applies to every
page. A red number on a page means something there is waiting for you.

At the top right:
- **Search or jump to** (or **Ctrl+K**): go to a page or month, search payments, or ask a question.
- **Light or dark.**
- **The eye** hides every amount as dots until you press it again.
- **The bell** lists what needs a look: budgets gone over (a trip's too), possible transfers, late payments, bills to match.
- **The gear** has the look, the eye's setting and the keyboard shortcuts.

Files can be dropped anywhere on the page. Statement PDFs are imported at once; a CSV waits for you to check its
account; photos, and PDFs dropped on the Groceries page, are read as bills.

A good first session:
1. Import the last few months of statements for each account ([step 1](#1-import-your-bank-statements)).
2. Look through **Transactions** and fix any categories that are wrong ([step 2](#2-check-the-categories)).
3. Set a few budgets ([step 3](#3-set-budgets)).
4. From then on, add bills as you shop and a new statement each month.

---

## 1. Import your bank statements

### UK and India

Money in each country is kept separately, in its own currency: choose **UK · £** or **India · ₹** at
the top of the dashboard, or at the top of the phone app. Totals, budgets, categories and the assistant
tools work on one country at a time, and never add pounds to rupees. Indian payments get their own
category rules (UPI payees, Swiggy, Zomato, BigBasket, electricity boards, recharges and so on).

Money sent to India stays a UK category (**Sent to India**). Money arriving in your Indian account is
income in the India view; the two are not matched.

### Statement PDFs (any bank)

HSBC (credit card and current account), Monzo, HDFC and City Union Bank have readers of their own. For any other
bank the app works out the layout itself, on the laptop and on the phone:

1. The first time, it shows a few of the payments it read and the totals. Give the account a name and press **Import**.
2. The next statement of that kind is imported without asking. If you have two accounts with the bank, untick
   **Import the next ones like this without asking**, so you choose the account each time.
3. If the statement prints no opening and closing balance, you are asked to type them, so the payments can be checked.

Some banks put a row number before the date, print the month before the day, write `1 234,56`, or have their own words
for their balances. The app then tries every way the page's dates, amounts and balances could be written, and takes an
answer only when it is the only one that adds up.

If that is not enough, such as when a dated line among the payments is not a payment, the app asks a model: on the
laptop the one on that computer, and on either Claude, OpenAI or Gemini if you turned on *Work out new statements* in
Settings. The model is shown a copy with every letter an x and every digit a 9, and fills in a short form saying where
things are. The app reads the real statement with that form and checks the sums as always.

However it was worked out, you are shown the payments as above, and the layout is kept, so the next statement like it
needs no model, on either device once they have synced.

It accepts a statement only when every balance follows from the one before and the payments lead from the opening to
the closing balance, or add up to the printed totals. Letters, invoices, scans and altered statements are refused.
**Undo** beside the result removes what the file added, and **Forget** under *Kinds of statement learned* removes what
was remembered: the bank's web address, its column headings and your account name, and, where a model helped, how dates and
amounts are written and the bank's words for its balances. Nothing else. A sync shares what
was learned, so each kind of statement is asked about once, on whichever device sees it first.

### HSBC, Monzo, HDFC and City Union Bank

HSBC and Monzo statements go to the UK view. HDFC and City Union Bank (CUB) savings account statements
go to the India view. Download HDFC statements from NetBanking (Accounts → Account statement → PDF);
both its monthly statement and its longer, yearly statement (pages headed "Page 1 of …", with separate
Withdrawal Amount and Deposit Amount columns) are read. Download CUB statements from its internet
banking or mPassbook. Both banks may ask for a password when a statement is opened.

1. Download the statement PDF from your bank's website or app.
2. In the dashboard open **Import → Import statement PDFs**, choose one or more PDFs and press
   **Import**. The account and its country are recognised from the PDF.
3. A statement is imported only if its rows add up to its printed balances or totals. If they don't,
   nothing is imported and you are told why.
4. Statements can overlap. Payments already imported are not added again, even from a statement in
   another layout (an HDFC yearly statement after the monthly ones, say) or one read on the phone: for
   each account, date and amount, only the payments beyond those already there are added. Two real
   payments of the same amount on the same day are both kept.

**Password-protected statements:** you are asked for the password when you import one. It is used once,
in memory, to open that file. Only the transactions (date, description and amount) are kept. The file,
its password, and the name, address and account number printed on the statement are never saved; they
are discarded as soon as the transactions are read. Long numbers in descriptions are replaced by
`[number]`.

**Balances:** HSBC current account, Monzo, HDFC and CUB statements also give the account's opening
balance. The earliest one imported is kept, so brought forward (Stats) and Balance (Transactions) start
from the money already in your accounts. Credit card statements don't add one.

&

### CSV exports (any bank)

1. Download a CSV of transactions from your bank's app or website.
2. Choose the country at the top, then under **Import** choose the account (or type a new name), choose
   the file and press **Import**.
3. If a card's file lists purchases as positive numbers, tick the box for that before importing.

Columns are found by their headings, below any account details the bank prints first: a date, a
description (`Description`, `Narration`, `Particulars` and others) and `Amount`, or separate money in
and out columns (`Paid in`/`Paid out`, `Deposit Amt.`/`Withdrawal Amt.`, `Credit`/`Debit`). Amounts
may end in Dr or Cr. A file with no heading row is read as date, description, amount. Dates can have
two- or four-digit years. Your bank's own headings can be added in the settings file
([how](CONTRIBUTING-BANKS.md#1-try-a-csv-first-no-code)).

### Things to know

- **Overlapping files are safe.** Payments already imported for that account are skipped.
- **Don't import a CSV and a PDF covering the same payments**, as they may be counted twice.
- **Paying off a credit card** from your current account is a transfer, not spending. Check it shows
  as **Transfer**, or card spending is counted twice.
  A repayment to a card with no statements here still leaves your account, and the **Carried forward** tile says how much.
- **Undoing a wrong import:** stop the app and copy `data\spend.db.bak` over `data\spend.db` straight
  away. That copy holds only the previous save.
- **A backup of everything:** open the gear, then **Backup**. Choose a password and **Save a backup** puts one locked file in
  your downloads. **Restore a backup** puts it back, here or on a new laptop, and keeps what was there before in a file
  ending `.before-restore.bak`. Nobody can reset the password. The phone's backups are separate.
- **Reminders:** the dashboard reminds you when an account's statement is due (a month after its last
  payment), and weekly about bills and gift cards.

## 2. Check the categories

Every payment gets a category from keyword rules (Tesco → Groceries, Netflix → Subscriptions, and so
on). In **Transactions**, each payment has a category box: pick one or type a new name and press
Enter.

- With **Also group similar payments** ticked, the payee's first words become a rule of your own. It
  moves matching payments now and in later imports, and wins over the built-in rules. Your rules are
  listed under **Your category rules**, where they can be removed. One removed on the laptop or the phone
  goes from the other at the next sync.
- The search box on **Transactions** looks through every date. Type a name, a category or an amount.
- **Group categories** puts categories one level under another (Groceries and Eating out start under
  Food). A parent's total and budget include its subcategories.
- **Bills** starts with subcategories: Electricity, Gas, Water, Rent, Wifi & broadband, Mobile, Council
  tax, Insurance and TV licence (India: no council tax or TV licence). The built-in rules file bills
  there (British Gas → Gas, Virgin Media → Wifi & broadband, EE → Mobile); anything else stays in Bills.
- On the phone, when choosing a category for a payment or adding one by hand, subcategories are listed
  under their parent ("Bills ›"). Type a name under **New category**, choose **On its own** or
  **Under Bills** (or another category), and press **Add**: it is made and chosen at once, and reaches
  the laptop at the next sync. On Stats, tap Bills to see each subcategory's total.
- On the phone, a payment's sheet closes when you drag it down by its handle, or from the top of the list.
- Built-in rules are in the code and can be changed ([how](CONFIGURATION.md#categories-and-keyword-rules)).

### Transfers between your own accounts

Money leaving one of your accounts and arriving in another is marked **Transfer** automatically when
the amounts match, the dates are within 4 days and the wording suggests a transfer. Check the
**Matched transfers** list. To undo one, give either side a different category. **Check these**
lists possible transfers that are still counted as spending. Moves to savings pots, and transfers to
accounts you haven't imported, need a rule.

A repayment to your own credit card counts as a transfer straight away, even before that card's statement is
imported, when the bank names the card as the account does (**HSBC Rewards** for *HSBC Rewards credit card*).

### Refunds
When a shop gives money back, the payment and the refund both stay in the list, marked as refunded, and what came back
counts neither as spending nor as income. Your accounts' balances still show both, as the bank does.

- **By itself:** money from the same shop, on the same account, within 120 days. The same amount is matched first; if only
  part came back, only the part you did not get back counts as spending. It counts in the month you paid.
- **By hand:** **Refunded?** on a payment (**This was refunded** on the phone), or **Is this a refund?** on money received,
  for a refund with another name or amount. You choose from what fits, up to a year apart.
- **Not a refund** undoes either one, and is remembered.
- Money from a person is never matched by itself, only by you.

### Money sent abroad

Payments in the category **Sent to India** (Remitly, Western Union, TapTap Send, Money2India,
Remit2India) are shown on their own and are not counted as UK spending. Put other payments in that
category yourself. The category name and the services are set in the code
([how](CONFIGURATION.md#categories-and-keyword-rules)).

## 3. Set budgets

On **Spending**, type an amount next to a category to set a monthly budget. A budget can also be set
for a range of months, and asked for through the [assistant](ASSISTANT.md) ("cap groceries at £300 a
month"). The dashboard and the phone warn when a category is over its budget or close to it, and when a
budget is about to end.

### Subscriptions and bills still to come

**Spending** also lists every regular payment (same payee, similar amount, roughly monthly, at least
three times) with what it costs a month and a year, and totals for all of them and for subscriptions
alone. A price rise is marked, and a payment whose next date is more than a week before the last
imported day, and never came, is marked **seems stopped** and left out of the totals.

**Still to come this month** lists the regular payments expected before the month ends, the total, and
the money left over after them. Statements arrive late, so this counts from the last day every account
in use is imported to, which is shown at the top: a payment due after that day may already be paid. One
due before that day that has not appeared is marked **late**.

### Worth a second look

**Transactions** lists, over the 60 days up to your newest imported payment, possible double charges
(the same amount to the same payee from the same account twice within two days, 10 pounds or more) and
payments at least three times what you usually pay that payee and 20 pounds above it. Most are fine,
such as a bigger shop; they are listed for you to check, not marked as wrong.

### Tax years

**Goals & net worth** has a table of income, spending, money moved into savings and money sent to India
for each tax year: 6 April to 5 April for UK money, 1 April to 31 March for Indian money. It shows which
days of each year are imported, so a part year is clear. It is for your own records, not tax advice.

## 4. Add bills (item-level spending)

Bills show what you bought, not just where. Every bill's items are stored, so the **Groceries** page
can show any product month by month.

### Photos of paper bills

1. Under **Groceries → Photos of bills**, choose one or more JPEG or PNG photos and press **Read bills**.
2. The text reader built into Windows reads them on this computer. The photo is deleted straight away.
3. What happens next:
   - **A bank payment fits** (same shop and amount, from a day before to four days after): the items are
     added to that payment. It stays on the bank's date and says when you ordered, if that was another day.
     Searching for the order date finds it, and the month you ordered in points to it.
   - **The shop charged several bills as one:** waiting bills from one shop that add up exactly to one bank
     payment go to it together, with all their items. If more than one payment or mix of bills fits, they wait.
   - **No bank payment yet** (the statement isn't out): the bill is added to your payments at once as
     **"Awaiting statement"**, so the spend is counted. When you import the statement later, it is swapped
     for the bank's payment, which takes the items. Nothing is counted twice.
   - **Paid in cash:** saved as a cash payment.
   - **Paid by gift card:** taken from that shop's card if you have recorded one with enough left.
     Otherwise it is added to your payments as a **"Gift card"** payment, counted at its full value, and
     waits under **Gift cards** for you to choose its card ([below](#5-gift-cards)).
   - **The shop could not be read, or is wrong:** type the missing name, date or total beside the bill and press **Add to
     payments**. For a bill already added, **Change shop** under the payment in **Transactions** corrects the name, until your
     bank's payment is matched. The phone and the laptop tell each other at the next sync.
   - **Wrong date, or paid by another gift card:** under the payment in **Transactions**, **Change date** corrects it (or the
     order date, once your bank's payment is matched), and **Paid by gift card** says that what the bill calls a card
     was a gift card. It asks first, and **Not paid by gift card** on the same payment puts it back.
   - **Paid part by gift card, part by bank card or cash:** one row, at the bill's full value. Opening it
     shows how much each paid. The gift card part is taken from the card of exactly that value: the shop's own, or one with no
     shop's name. If there is none, it comes off the shop's card with enough left, or off cards for many
     shops (one4all, Love2shop): as many as it takes, from that month and, for more than £100, the month before.
     Otherwise it is only counted in the **Gift cards** total.
     If the bill's gift card line cannot be read, it is worked out: the shop took one smaller payment in those days, a
     whole number of pounds short, and later payments on that account are already imported. Underneath, the two amounts stay separate, because your bank's statement has only its part.
   - **Several bills in one PDF:** each is read. Invoices paid together (the same payment reference or order) are
     saved as one bill, because your bank shows one payment. A second copy of a bill is left out.
   - **The bill can't be read, or more than one payment fits:** it waits under **Check**, where you can
     correct the lines and choose the payment.

Bills with an AMOUNT and a SAVING column (Iceland, for example) count each item at its price less its
saving. When a multi-buy saving comes after the total, the **balance due** is taken as what was paid.

On the phone, open a payment that has items and tap **Edit items** to correct a name, how many, or the
price of any line. The correction is sent to the laptop at the next sync and replaces its list for that
payment.

Flat, well-lit photos read best. A bill held in the hand, tilted or curled, is fine. HEIC photos are
not supported: set your phone's camera to JPEG, or convert the photo first.

### Receipts from a website

Any shop's PDF works: an Amazon invoice, an order confirmation, a tax invoice. The shop, the day you bought it, each
product with its quantity and price, delivery and money off are read. Prices that add up to the total are preferred; if
none do, correct the items after the bill is read. You can then ask the assistant "what did I buy from Amazon in February?". Upload the PDF with the bills, or copy its text and use **Or paste receipt
text**.

### Other receipt files

- **Amazon:** request your order history under "Request your data" in your Amazon account, then import
  the order history CSV under **Import → Receipts**.
- **Any shop:** a CSV with the header `date,store,item,quantity,total`, where total is the amount paid
  for that line.

### Grocery items from memory

Under **Grocery payments** you can type items from memory (price optional), or choose **Do not remember**.
A payment whose items look misread (they come to more than was paid, have no price, or have a garbled name) says
so: click **Review items** to correct or remove them. Items from other shops are listed apart from groceries.

### Food types

Each item gets a rough food type from words in its name. These are kinds of food, not nutrient amounts:

| Type | For example |
|---|---|
| Protein | meat, fish and eggs |
| Greens | spinach, lettuce, kale, coriander, methi (also counted as vegetables) |
| Vegetables | onions, tomatoes, carrots, beans |
| Fruit | bananas, apples, berries |
| Dairy | milk, cheese, yoghurt, paneer, tofu |
| Drinks | milk, juice, water, tea, coffee |
| Grains | rice, flour, pasta, oats, lentils, and bread |
| Bakery | bread, rolls, cakes |
| Snacks and sweets | chocolate, crisps, biscuits |
| Household | washing powder, kitchen roll, soap |

An item can be more than one (milk is dairy and a drink). Anything not recognised is **Other**. Under
**Items you bought**, the chips show the spend on each type and narrow the list to one. To change an
item's type, open the product and tick the types that fit; **Use the suggested type** undoes it. The
[assistant](ASSISTANT.md) uses the same types for questions such as "how much protein did I buy last month?".

### Product names

Till receipts shorten names. Products are grouped by name, ignoring capitals, punctuation and codes,
and **Rename or merge** joins other spellings. A name with no familiar word in it may be looked up on
Open Food Facts (only the product name is sent; [details](DATA-HANDLING.md#what-leaves-your-computer)).
It is filled in by itself only when exactly one clear result fits. Otherwise **What are these products?**
asks you, and your answer is remembered. Set `lookup=off` in your settings to send nothing.

## 5. Gift cards

Payments to gift card shops (built-in: VoucherStoreUK and PerksAtWork), and those the bank itself calls a gift card, go to the **Gift cards** page
instead of the transaction list and spending, because buying a card is not spending. When you record a purchase made with a
card, its full value counts as spending on that day, and what you saved on the card is shown beside it. A
card counts as worth what you paid until you enter its real value, which is often more. (Cards that an older version
valued at 20% more keep that guess until you change it.)

**Anyone else:** a payment to a person or an ordinary shop is never filed as a gift card by itself. Set that
one payment's category to **Gift cards** under Transactions; other payments to the same payee stay as they
are, now and in later imports. **Not a gift card**, on the card, turns it back into a normal payment (undo
any purchases on it first).

**The total:** at the top, everything your gift cards are worth, less everything paid by gift card, is what is left.
Bills count there whether or not it is known which card paid them, so choosing a card is optional.

**Old cards:** cards you used up without recording on what still count as money left. Under **Your cards**, choose a day
beside **Cards bought before** and press **Mark as used up** (on the phone, **Mark old cards as used up**). Nothing is added to
your spending. Bills from before that day can still be put on them, and **Undo**, or **Not used up** on a card, puts it back.
**Record as spent** is different: it adds what is left on the cards to your spending.

**Passed on to a friend:** when money you received is exactly what a card cost you, or what two to five cards of one
price did, it is listed under **Did a friend pay you back for these?** Press **Yes, paid back** or **No**. For a larger payment,
say the card and a share of a meal out, open the card and choose it under **A friend paid me back with…** (on the phone,
**Friend paid me**). Only the card's price is taken from the payment, so what is left of it can cover another card. A card
paid back no longer counts as money left. Nothing is matched until you say so, and **Not paid back** undoes it. The
payment itself stays as it is, so it still counts as money received that month.

**Groceries and shopping apart:** cards are listed in two groups, each with what is left. A card belongs where the shop
in its name does (Tesco, Waitrose: groceries; Amazon, one4all: shopping & electronics), else where it was used; a
PerksAtWork card that says neither is for groceries, any other for shopping. **Save card** (**Edit card** on the phone)
moves one to the other group.

**Bills paid by gift card:** a bill photo that shows it was paid by gift card is added to your payments
straight away (on the laptop or the phone), at its full value. To say which card, under **Gift cards → Card not known
(optional)**, pick the card it was paid with (the shop's own card is suggested) and press **Link to
card**. It then comes off the card's balance. **Undo** on
the card puts it back in that list. If it was not paid by gift card after all, press
**Paid by bank card** (it then takes the bank's payment, now or when the statement arrives) or **Paid in cash**.

**Screenshots:** under **Gift cards**, choose a PNG or JPEG screenshot of a card or a purchase history
and press **Read screenshot**. Only the shop, amount, date and order number you confirm are kept. The
image is deleted straight away, and card numbers and PINs are never stored. Each card is matched to
its payment by date. Cards dated after your latest statement wait under **Waiting for the next
statement** and are saved by themselves when the payment is imported.

## 6. Savings, goals and net worth

- **Current savings** is what is in savings now: payments in the **Savings** category, put in less taken out.
  They are neither spending nor income, so they have their own dark yellow colour and their own **SAVINGS** filter
  in Transactions. On the phone, see **Stats → Savings**; on the laptop, Overview and **Goals & net worth**. Interest
  is not included.
- **Starting amount** (optional): if you already had savings before your first statement, add them with **Add a starting
  amount** on the phone's Savings tab, or under the Savings table on the laptop. Without it, savings come only from your
  statements. It can be changed or removed at any time, and syncs both ways.
- **Left over so far** (Overview) is income less UK spending, money sent abroad and unused gift card
  money, up to the latest day every account in use is imported to. Hover over it to see the sum. It is
  not a bank balance.
- **Money carried forward:** what was left over in earlier months is shown on each month. Gift cards count
  when you buy them, so what you later buy with one is not taken off again; the same goes for cash.
- **Balance (phone):** on Stats and Transactions, the money in your bank and card accounts: each account's
  opening balance plus every payment on it. Savings, money sent abroad and gift cards bought all count;
  a move between two of your own accounts, such as repaying a credit card, cancels out. A credit card counts
  as what you owe on it, never its limit. Cash, gift card and points accounts are left out.
  It matches your banks when every account's statements are imported from the earliest one.
- **Goals & net worth:** net worth is the money in your accounts and your tracked savings, both from your statements, plus the
  assets and less the debts you type in. What you type in is never given to the language model. If you type in savings, a
  bank account or a credit card yourself, the ones worked out from statements are left out, so nothing counts twice.
- **Insights → Review this month:** budgets exceeded, categories well above your last three months,
  fees, frequent payees, and regular payments that rose. The app works out every figure. The local
  model only adds suggestions, and any suggestion that contains a number is dropped. It is not
  financial advice.

## 7. Trips

What a holiday cost, in one place: **Trips** on the laptop, or the trips line on **Stats** on the phone. Give a trip a
name and its dates, and, if you like, a budget for all of it and limits for hotels, food and so on.

- **Which payments count:** card payments made abroad in those dates (or up to three days later, as banks can be slow)
  are added by themselves. Anything else you paid in those dates is only listed under **Is this part of the trip?**, and
  regular payments such as rent are not even asked about. Some foreign shops charge in pounds, so look through that list.
- **Paid before you left?** Put the flight or hotel on the trip from the payment itself: **Part of a trip** on the phone,
  or the **Trip** choice beside it in Transactions on the laptop. That works whatever its date.
- **Your choice stays.** It is about that one payment only, and the app never changes it.
- **What it went on:** flights, hotels, food, local transport, activities, shopping and other. The app suggests one and
  you can change it. A booking for two things can be split. These are separate from your categories, so months and
  monthly budgets stay as they were.
- **Other currencies:** the cost is always what your bank charged. The foreign amount is shown beside it when the
  statement prints it: Monzo and HSBC cards, for statements imported from now on. For cash, **Add spending** on the
  phone takes the foreign amount and the rate you got.
- **Cash:** count either what you took out or what you bought with it. The trip warns you when it has both.
- **Removing a trip** keeps its payments.

Trips sync both ways. An assistant can be asked "what did the hotel cost in Tyrol?" ([tools](ASSISTANT.md)); it reads
the laptop's data, so sync the phone first.

## 8. Ask questions

Type a question on **Insights**, such as "groceries by month this year" or "how much at Tesco since
June". A model on your own computer turns the question into a filter, and the app does the adding up,
so figures come from your data and not from the model. This needs a [local model](ASSISTANT.md),
or a cloud model.

### Choosing a model

Open the gear, then **Reading and answers**. **On this computer** is the default and sends nothing out. For a cloud
model, choose the company, paste your own key, choose a model, and turn on what it may do: read unclear bills,
answer questions, or both. It can look at payments and add or change a budget, nothing more. Read
[what is sent](DATA-HANDLING.md#if-you-turn-on-a-cloud-model) first. The key is kept on this laptop; **Forget key** deletes it.

### A bill counted twice, or its total misread

If a bill's items add up to exactly what the bank took at that shop, but its printed total was read differently, the
bill goes on the bank's payment and the page says so. A payment that only a bill made has a **Remove** link in Transactions,
which takes it away with its items. The bank's own payments can't be removed.

### Bills the app can't read

When a bill's shop, date or sums don't work out, the model reads the picture again. The app checks its answer: the
items must make the total, the payments must too, and the amounts and the shop's name must be ones the app's own reader also saw. If so, it is
saved and says who read it. If not, it waits under **Check** with the reason. A phone sends an unclear bill to its paired
laptop for this, or to a cloud model if you turned one on [in the phone app](PHONE-APP.md#ask-and-a-cloud-model); with
neither, the bill waits for you as before.

## 9. Your database

`data\spend.db` is an ordinary SQLite file. You can open it with any SQLite tool (stop the app first,
or open it read-only). See [HOW-IT-WORKS.md](HOW-IT-WORKS.md#database) for the tables.

## 10. Useful commands

```powershell
# Print the shape of a statement PDF, with letters and digits replaced (for adding a layout)
java -jar spend.jar pdf-layout "C:\path\to\statement.pdf"

# Read a statement without importing it: each row's date, amount, category and masked description,
# then the totals (optionally saved to a file). Asks for the password if the PDF has one.
java -jar spend.jar statement-check "C:\path\to\statement.pdf" report.txt

# Print the structure of an unknown JSON or CSV export, without its values
java -jar spend.jar describe "C:\path\to\export.json"

# Forget all paired phones
java -jar spend.jar phone-link --forget

# Check whether Enable Banking lists your banks (for a possible automatic bank feed later).
# Needs a free Enable Banking sandbox application and its private key, kept outside this folder.
java -jar spend.jar check-banks YOUR_APPLICATION_ID C:\path\to\YOUR_APPLICATION_ID.pem
```

Run these with Java 25 (or use `.\start.ps1 pdf-layout "..."`). Read their output before sharing it
with anyone.
