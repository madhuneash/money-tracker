# Publishing on Google Play

[← Back to README](../README.md)

What to upload, the words to paste, and suggested answers for Google's forms. Google's rules change and the answers are
yours to give, so read each one before you submit it. Checked against Google's pages on 1 January 2027.

## 1. Before you start

- Open a [Play developer account](https://support.google.com/googleplay/android-developer/answer/6112435) (US$25, once).
  Your legal name, country and developer email are
  [shown publicly](https://support.google.com/googleplay/android-developer/answer/13628312), so use an email address made for this.
- Put that address in `gradle.properties` in the `.gradle` folder of your home folder, so that reports of AI answers reach
  it: `supportEmail=you@example.com`. Never write it in this project. Then build again.
- Push [PRIVACY.md](PRIVACY.md): its page must open for anyone before Google's review.

## 2. Build the file to upload

```powershell
cd android; $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"; .\gradlew.bat bundleRelease
```

The file is `android\app\build\outputs\bundle\release\app-release.aab`. Every upload needs a higher `versionCode` in
`android\app\build.gradle.kts`.

**Signing.** When Play asks about app signing, choose to **use your own key** and give it the existing release key with the
tool it offers. Then people who installed the app from GitHub can update from Play. If Google makes a new key instead, they
would have to back up, uninstall, install from Play and restore. This can only be changed before open testing or production.

## 3. Store listing

The pictures are in `packaging/play-store`: `icon-512.png`, `feature-1024x500.png` and `screenshot-1.png` to
`screenshot-8.png`. All show invented data.

**App name** (30 letters at most):

> Money Tracker: Private Budget

**Short description** (80 at most):

> Read bank statements and bills on your phone. Budgets, gift cards and trips.

**Full description** (4,000 at most):

> Money Tracker shows where your money goes, without handing your bank details to anyone. Open a statement or photograph a bill, and the app reads it on your phone and sorts it for you.
>
> YOUR DATA STAYS WITH YOU
> • No account, no adverts, no tracking
> • Everything is kept on your phone in an encrypted database, behind a PIN, fingerprint or face
> • It never asks for your bank login
>
> STATEMENTS AND BILLS
> • Import PDF or CSV statements from many banks. If the sums don't add up, nothing is imported
> • Photograph a bill, choose a picture, or share an invoice straight to the app
> • See each item you bought, and have the bill matched with its payment
>
> EVERYDAY MONEY
> • Spending by month and category, with budgets
> • Accounts, credit cards and savings
> • Refunds matched, so money you got back does not count as spent
> • Gift cards: what you paid, what they are worth and what is left
> • Trips with their own budget and foreign currencies
> • Separate books for the UK (£) and India (₹)
>
> ASK ABOUT YOUR MONEY (OPTIONAL)
> Add your own key for Claude, OpenAI or Gemini and ask things like "How much did I spend on groceries last month?". It is off until you turn it on and agree. The model can only look things up, never change anything, and never sees your statements. The service may charge you. AI can make mistakes, so check figures that matter.
>
> MOVING PHONES
> Make one password-protected backup file, keep it where you like, and restore it on your new phone.
>
> Money Tracker keeps records only. It cannot move money, and it gives no financial advice. It is not connected with any bank, shop or AI company. The code is open source.

**Category:** Finance. **Privacy policy:** the address of [PRIVACY.md](PRIVACY.md) on GitHub, which the app's
Settings, **Privacy policy**, also opens. The app takes it from where the project was cloned, so build it from a clone.

## 4. Forms (App content)

| Form | Suggested answer |
|---|---|
| Ads | No |
| App access | All of it opens without a login: you make your own PIN when it first starts. Add a note: "Optional AI features need the user's own key. Everything else works without one." |
| Target audience | 18 and over |
| Content rating | Utility. No violence, sexual content, gambling or contact between users. If asked about AI chat, say yes: the optional Ask tab |
| Financial features | The [list](https://support.google.com/googleplay/android-developer/answer/13849271) has no budget tracker, and the app offers no loans, payments, investing or advice, so "My app doesn't provide any financial features" looks right. If in doubt, ask Play support first: [financial products need an organisation account](https://support.google.com/googleplay/android-developer/answer/13634885) |
| AI-generated content | The [policy](https://support.google.com/googleplay/android-developer/answer/13985936) asks for reporting without leaving the app. **Report this answer** takes the reason and hides the answer in the app; sending it to you then opens an email or GitHub, as the app has no server. A reviewer could ask for more |
| Government, health, news | No |

### Data safety

For Google, data is "collected" when it leaves the phone, even if it goes to a service the user chose and not to you.

- **Does the app collect or share any of the listed data?** Yes.
- **Encrypted in transit?** Yes.
- **Can users ask for their data to be deleted?** You hold none. Uninstalling deletes what is on the phone. Explain this if asked.

| Data type | Collected | Shared | Required? | Purpose |
|---|---|---|---|---|
| Financial info: purchase history | Yes | No* | Optional | App functionality |
| Financial info: other financial info | Yes | No* | Optional | App functionality |
| Photos and videos: photos (bills) | Yes | No* | Optional | App functionality |
| Personal info: name and address (can be printed on a bill) | Yes | No* | Optional | App functionality |
| App activity: other user-generated content (questions) | Yes | No* | Optional | App functionality |

Do not say it is processed "ephemerally": the AI service may keep it under its own terms.

\* Google leaves out of "shared" what is sent after a clear notice in the app and the user's agreement
([definitions](https://support.google.com/googleplay/android-developer/answer/10787469)). The app asks for that before each of the two
uses. Google's bill-reading library works on the phone, and the part of it that reports usage is removed from this app.

## 5. Test, then launch

1. Try the upload in **internal testing** first, on your own phone.
2. Start a **closed test**. A new personal account needs
   [at least 12 testers, opted in for 14 days in a row](https://support.google.com/googleplay/android-developer/answer/14151465). Ask them
   to use the app and tell you what they think: Google asks what you learned.
3. On the Play Console dashboard, **apply for production access**. The review usually takes up to 7 days.
4. Release to production, to a small share of people first.
