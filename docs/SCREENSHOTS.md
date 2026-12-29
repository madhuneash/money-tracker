# A tour in pictures

[← Back to README](../README.md)

Every picture here was taken from **invented data**: a made-up household with a made-up salary and shop
visits. None of it is anyone's real spending. To take them again after changing the look, run
`.\scripts\screenshots.ps1` ([how](TESTING.md#pictures-for-the-docs)).

## Laptop dashboard

### Overview
Money brought forward from earlier months, this month's income and expenses, what is carried forward,
what is in savings, the savings rate, and six months of spending at a glance. Click a bar to open that month.

![Overview page of the dashboard](images/laptop-overview.png)

The same page in the light theme (🌓 switches):

![Overview page in the light theme](images/laptop-overview-light.png)

### Spending
Each category against last month and its budget. Here, eating out is over its budget. Regular bills
are found by themselves, with a warning when one goes up.

![Spending page with budgets and regular bills](images/laptop-spending.png)

### Transactions
Every payment, searchable, with its category. Change a category and tick **Also move similar
payments** to make a rule. Transfers between your own accounts are matched and left out of spending.

Tick several payments (Shift+click for a run of them) to move them together.

![Transactions page](images/laptop-transactions.png)

### Finding things
Ctrl+K goes to any page or month, searches payments or asks a question. The bell lists what needs a look.

![The command box](images/laptop-find.png)
![The notifications drawer](images/laptop-notifications.png)

### Groceries
Add bill photos or receipt PDFs. Each grocery payment shows the items from its bill. One without a bill
says so, and you can type what you remember.

![Groceries page with items from bills](images/laptop-groceries.png)

### Gift cards
Buying a gift card isn't spending. What you pay counts when you use the card, and the discount shows as
saving. Cards can be read from screenshots.

![Gift cards page](images/laptop-gifts.png)

### Trips
What a holiday cost and what is left of its budget. Payments made abroad are added by themselves; ones at home are only asked about.

![Trips page](images/laptop-trips.png)

### Goals and net worth
Balances and savings goals you type in yourself, with how much a month a goal needs.

![Goals and net worth page](images/laptop-goals.png)

### Insights
Ask in plain English. A model on your own computer turns the question into a filter, and the app does
the maths. If you turn on a cloud model, it answers in words, using the app's own totals.

![Insights page answering a question](images/laptop-insights.png)

### Import
Statement PDFs, bank CSVs and receipt files, with a list of what has been imported.

![Import page](images/laptop-import.png)

## Phone app

<table>
<tr>
<td align="center" width="25%"><img src="images/phone-pin.png" alt="Choosing a PIN" width="200"><br><b>PIN lock</b><br>A 6–12 digit PIN, with fingerprint or face as an option. The database is encrypted.</td>
<td align="center" width="25%"><img src="images/phone-stats.png" alt="Stats with ring chart" width="200"><br><b>Stats</b><br>Spending by category, then what was brought forward, came in, went out and carries on. Swipe for other months.</td>
<td align="center" width="25%"><img src="images/phone-budget.png" alt="Budgets" width="200"><br><b>Budget</b><br>Each budget's progress and pace. Tap one for its payments or to change it, or add another.</td>
<td align="center" width="25%"><img src="images/phone-transactions.png" alt="Weekly transactions" width="200"><br><b>Transactions</b><br>Who was paid, day by day, with week, month, year and calendar views and search.</td>
</tr>
<tr>
<td align="center"><img src="images/phone-calendar.png" alt="Calendar view" width="200"><br><b>Calendar</b><br>Each day's total. Tap a day to see its payments.</td>
<td align="center"><img src="images/phone-add.png" alt="Adding a payment" width="200"><br><b>Add a payment</b><br>A keypad for cash spending, with simple sums.</td>
<td align="center"><img src="images/phone-accounts.png" alt="Accounts and import" width="200"><br><b>Accounts</b><br>Importing statements and bills at the top, then each account's payments, month by month.</td>
<td align="center"><img src="images/phone-add-choice.png" alt="The + button's menu" width="200"><br><b>Add a transaction</b><br><b>+</b> takes a photo of a bill, picks photos you have, or lets you type it in.</td>
</tr>
<tr>
<td align="center"><img src="images/phone-settings.png" alt="Settings" width="200"><br><b>Settings</b><br>Security, how your data is protected, and pairing with the laptop.</td>
<td align="center"><img src="images/phone-ask.png" alt="The Ask tab" width="200"><br><b>Ask</b><br>Questions answered by a cloud model with your own key. Off until you turn it on.</td>
<td align="center"><img src="images/phone-cloud.png" alt="Choosing what a cloud model may do" width="200"><br><b>Reading and answers</b><br>What the model may do. Statements are never sent.</td>
</tr>
<tr>
<td align="center"><img src="images/phone-gifts.png" alt="Gift cards" width="200"><br><b>Gift cards</b><br>What is left on each card. Name a card, and choose which card paid a gift card payment.</td>
<td align="center"><img src="images/phone-trip.png" alt="A trip" width="200"><br><b>Trips</b><br>What a holiday went on, against its budget, with bookings paid earlier.</td>
<td align="center"><img src="images/phone-savings.png" alt="Savings" width="200"><br><b>Savings</b><br>What is in savings now, what went in and came out, and every payment behind it.</td>
<td align="center"><img src="images/phone-paid-back.png" alt="Paid back for a gift card" width="200"><br><b>Paid back</b><br>Money from a friend that matches the price of a card you passed on.</td>
</tr>
</table>

The phone app blocks screenshots on a real phone (`FLAG_SECURE`). These were taken inside the app's own
test on an emulator.
