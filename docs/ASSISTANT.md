# Local AI assistant

[← Back to README](../README.md)

Two optional features use a language model. Both work only with a model running on **your own
computer**. Everything else in the app works without one.

## 1. Questions in the dashboard

Type a question on **Insights**, such as:

- "groceries by month this year"
- "how much at Tesco since June"
- "eating out last month by shop"

The model turns the question into a filter (categories, shops, dates, grouping), and the app adds up
your data itself, so the model never does the maths. The model is sent **only** today's date, your
question, your category names and account names. Long numbers in them are masked first. It never sees
your payments.

**Review this month** (on Insights) works the same way: the app works out every figure, and the model
only adds wording. Any suggestion from the model that contains a number is dropped.

### Setting it up

Any server with an OpenAI-style `/v1/chat/completions` endpoint will do, for example:

| Server | Typical address |
|---|---|
| llama.cpp (`llama-server`) | `http://127.0.0.1:8080` |
| Ollama | `http://127.0.0.1:11434` |
| LM Studio | `http://127.0.0.1:1234` |
| vLLM | `http://127.0.0.1:8000` |

Put the address and model name in `money-tracker.properties` ([CONFIGURATION.md](CONFIGURATION.md)):

```properties
llm.url=http://127.0.0.1:11434
llm.model=qwen2.5:14b-instruct
```

If the server needs an API key, put the key alone in `data\llm-key.txt` (or set `llm.keyfile`). The app
refuses any address other than `127.0.0.1` or `localhost`, so a typo can't send your question online.
A mid-sized instruction-tuned model (7B–30B) works well. The answers depend on the model following the
filter format.

## 2. Tools for an assistant (advanced, optional)

If you run an AI assistant that supports **MCP** tools (in WSL, or directly on this computer), the app
can offer it tools to answer questions about your money and to manage budgets. They are called the
"personal agent" tools in the code. They are off unless you set them up.

| Tool | Does |
|---|---|
| `list_categories` | Category names, accounts, and the dates each account is imported from and to |
| `spending_total` | Totals over any dates, with categories or words left out |
| `list_payments` | Payments matching a filter |
| `list_bill_items` | Items on your bills and receipts, by dates, shops, item words and [food types](USING.md#food-types): price paid, quantity, price each, money off, food types and the payment each bill belongs to, with spend for each type. Till short forms match, so "chocolate" finds "MILK CHOC 100G". "How much protein did I buy?" lists the meat, fish and eggs: kinds of food, not grams |
| `month_summary` | Income, spending and the biggest categories for a month |
| `savings` | Current savings (put in, taken out and held now), and what is left over so far, as on the dashboard |
| `trips` | Trips by name: spent, budget left, the cost of hotels, flights, food and so on with the payments behind each, and payments still to be confirmed. If two names fit, it lists them so the assistant can ask which |
| `unusual_payments` | Possible double charges and payments far above what you usually pay that payee, from the last 60 days imported |
| `tax_year_summary` | Income, spending, money into savings and money sent to India for each tax year (UK 6 April, India 1 April). Not tax advice |
| `regular_payments` | Regular payments and subscriptions with their monthly and yearly cost, price rises, ones that seem stopped, and the bills still to come this month with the money left over after them |
| `gift_cards` | Gift cards, newest first: when bought, paid, value, what is left and the purchases made with each, plus the last card and last purchase recorded, so you know which screenshots are still to add. Only reads, gives no order numbers, and is not offered to cloud models |
| `list_budgets` | Budgets and their months |
| `add_budget`, `update_budget`, `extend_budget`, `remove_budget` | Change budgets, and only budgets. Adding one needs your own words on whether it repeats (12 months); without them the app refuses, so the assistant has to ask |

Every tool takes a `country`: `uk` (the default, in pounds) or `in` (India, in rupees). Each country's
money is separate, and every answer says which country and currency it is in, so the assistant never
adds the two together. Ask "how much did I spend on groceries in India last month?" and it passes
`country: in`.

Every answer also includes budget warnings (over budget, or a budget ending soon) so the assistant can
remind you.

**Unlike dashboard questions, these tools let the assistant read your payments.** Use them only with a
model that runs on your own computer.

### Security

- **Off by default.** They run only when `data\personal-agent-token.txt` exists, holding a random token of at
  least 32 characters. Delete the file to switch them off.
- **Only this computer can reach them.** By default they listen on the private network between Windows
  and WSL; with `personal-agent.listen=local`, on 127.0.0.1 only. Never on Wi-Fi or the local network
  (port `personal-agent.port`, 8431 by default), and every request must carry the token.
- **Rate-limited**, with request size limits.
- **Bank data is read-only.** The tools can change budgets only.
- **Owner only, checked by the Money tracker.** Only the owner's token is accepted, and it gives every tool. There
  is no guest access: any other role sees no tools and every call is refused, whatever the request says. Every
  call's arguments are checked first (unknown fields, types, ranges, dates, fixed choices), and a
  refusal names no data. The rules are in `src/spend/assistant/AgentPolicy.java`.
- **Audited.** Every request is added to `data\audit\personal-agent-audit.jsonl`: time, request and session id,
  role, tool, the arguments' shape (no words or amounts), the decision and how long it took. Each line is chained
  to the one before by its hash. See it with `java -jar spend.jar audit` (`--denied`, `--last N`, `--verify`).
- **Local model only.** The bridge (`personal-agent/money_tracker_bridge.py`) refuses to offer any tools while the
  assistant's config names a cloud model service. This catches mistakes, not someone determined: it reads
  the setting names configs commonly use (`provider`, `model`, `base_url`), so point `AGENT_CONFIG` at the
  file that really chooses your assistant's model.

### Setting it up

1. Make a token:

```powershell
$t = -join ((1..48) | ForEach-Object { '{0:x}' -f (Get-Random -Maximum 16) })
Set-Content data\personal-agent-token.txt $t -Encoding ascii -NoNewline
```

2. Copy `personal-agent/money_tracker_bridge.py` to your assistant's folder (in WSL, or on this computer with `personal-agent.listen=local`). Put the same token in the
   file the bridge reads (by default `~/.personal-agent/money-tracker/token`), readable only by you
   (`chmod 600`). If your assistant keeps its files elsewhere, set `MONEY_TRACKER_TOKEN_FILE` (the token)
   and `AGENT_CONFIG` (the assistant's config, checked for cloud model services) in the server's `env`.
   Set `MONEY_TRACKER_PORT` if you changed `personal-agent.port`.
3. Add the bridge to your assistant's MCP servers as a **stdio** server: `python3 /path/to/money_tracker_bridge.py`.
4. Start the tools on Windows with the dashboard (`.\start.ps1`), on their own (`.\start.ps1 personal-agent`), or
   at every sign-in without a window (`.\personal-agent\autostart.ps1`; remove them with `.\personal-agent\autostart.ps1 -Remove`).

The bridge needs nothing but Python's standard library, and the assistant needs no access to the
Money tracker's files.

### Where the assistant runs

| Assistant runs | Money tracker setting | Bridge |
|---|---|---|
| In WSL on the same PC | `personal-agent.listen=wsl` (the default) | Finds Windows as WSL's default gateway each time, so it keeps working when that address changes |
| Directly on the same computer: Windows, or macOS and Linux if the app runs there | `personal-agent.listen=local` | Connects to 127.0.0.1. Run it with that system's Python 3 |
| On another computer | Not supported | The tools never listen on the network |

`MONEY_TRACKER_URL` (in the server's `env`) overrides where the bridge connects, for example
`http://127.0.0.1:8431/mcp`. It must be plain `http://` to this computer or a private address; anything
else switches the tools off. On macOS and Linux, reading bill photos on the laptop is not available (it
uses the Windows text reader); the assistant tools themselves do not need it.

### Changing the tools

The tools and their descriptions are in `src/spend/assistant/PersonalAgent.java` (the `TOOLS` list, and `call()` for what each does). The text that
tells the assistant how to use them is in the same file. Keep any new tool read-only unless there is a
good reason, and declare tools that change data with `change(...)` rather than `tool(...)`. Give every new tool
its roles and arguments in `AgentPolicy.java` too: a tool missing there is refused as unknown, for everyone.
`test/spend/SecurityTest.java` checks the roles, argument checks and audit log.
