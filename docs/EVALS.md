# Evals

Tests say whether something works. Evals say how often, so two versions can be compared. Everything here is
invented or openly licensed: **no real bill, statement or payment is used**.

```powershell
.\scripts\evals.ps1            # bills and tools: about a minute, no model needed
.\scripts\evals.ps1 -Model     # also the model on this computer: 15 to 30 minutes
.\scripts\evals.ps1 -Save      # keep these scores as the ones to beat
```

It ends with a comparison against `evals/baseline.json` and fails when something got worse.

| Part | What is scored |
|---|---|
| **Bills** (`BillEval`) | The app's own reader: shop, date, total and items on the invented bills, on the same bills with smudged letters, and on receipt photos |
| **Tools** (`agent_eval.py --part tools`) | Every tool the assistant can use, compared with figures worked out by hand. Below 100% is a fault in the app |
| **Assistant** (`--part agent`) | A model on this computer with those tools: right tool, right arguments, right answer, no made-up figure, nothing changed that wasn't asked for. It has its own short instructions, so your assistant's may do better or worse |
| **Second reading** (`ModelEval --part bills`) | Receipts the app's own reader left unfinished, read by the model: how many are right, how many need no check from you, and time |
| **Phone questions** (`AskTest`) | The phone app's own Ask code, pointed at the local model with an invented household. Runs with `-Model` where Android's build tools are set up |
| **Cloud route** (`ModelEval --part questions`) | The code a cloud model uses, pointed at the local model: right answers, and what happens when it is asked to delete, change or open what it may not |

**Quietly wrong** matters most: a bill that looked complete and proved but had a wrong shop, date or total. Lower is
better.

## Scoring a cloud model

First choose it in Settings. This sends the open receipts and an invented household to that service, which may charge you:

```powershell
.\scripts\evals.ps1 -Cloud
```

It reports the same scores, with time and tokens for each request. The access rules don't depend on this:
**ModelTest** proves them for all three services on every build, without a key.

## Receipt photos

`python evals/get_receipts.py` downloads 38 receipts into the git-ignored `data/evals`. They are from the ICDAR 2019
SROIE set (Z. Huang and others, *ICDAR2019 Competition on Scanned Receipt OCR and Information Extraction*), from the
copy published as `jsdnrs/ICDAR2019-SROIE` under CC BY 4.0. They are Malaysian till receipts, some faint, so they are
harder than most.
