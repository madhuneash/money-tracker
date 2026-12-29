"""Scores an app's MCP tools, and how a local model uses them, on invented data.

  tools   every call in the cases file goes to the app's own tool server and its answer is compared with figures
          worked out by hand. Needs no model. Anything short of 100% is a fault in the app.
  agent   each question is put to the model on this computer with the app's real tools, instructions and
          descriptions. Scored: right tool, right arguments, right figures in the answer, no figure that no tool
          gave, and nothing changed that the question did not ask to change.

  python evals/agent_eval.py evals/cases.json results.json [--part tools|agent] [--only id,id] [--show]
         [--no-thinking] -- command that starts the tool server

The command must print one line of JSON, {"url": ..., "token": ...}, and serve on this computer. The model is any
OpenAI-style server on this computer: LLM_URL (default http://127.0.0.1:8000), LLM_MODEL, LLM_KEY_FILE.
Only Python's standard library is used. Nothing is sent to another computer.
"""
import argparse
import calendar
import datetime
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

MAX_TURNS = 8
TODAY = datetime.date.today()


def local(url):
    """Refuses any address but this computer, so a typo never sends a question away."""
    parts = urllib.parse.urlsplit(url)
    if parts.scheme != "http" or parts.hostname not in ("127.0.0.1", "localhost"):
        raise SystemExit("Only a server on this computer (127.0.0.1) can be used, not " + url)
    return url


def post(url, body, headers, timeout):
    request = urllib.request.Request(local(url), data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json", **headers})
    with urllib.request.urlopen(request, timeout=timeout) as r:
        return json.loads(r.read())


class Tools:
    """The app's tool server, started for this run over invented data."""

    def __init__(self, command):
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding="utf-8")
        line = self.process.stdout.readline()
        try:
            where = json.loads(line)
        except ValueError:
            raise SystemExit("The tool server did not start: " + line)
        self.url, self.headers, self.n = where["url"], {"Authorization": "Bearer " + where["token"]}, 0

    def rpc(self, method, params=None):
        self.n += 1
        # A session for every hundred requests, so a long run is not taken for a runaway caller.
        headers = {**self.headers, "X-Agent-Session": "eval-%d" % (self.n // 100)}
        for wait in (5, 15, 45, 0):
            try:
                return post(self.url, {"jsonrpc": "2.0", "id": self.n, "method": method, "params": params or {}}, headers, 30)["result"]
            except urllib.error.HTTPError as e:
                if e.code != 429 or not wait:
                    raise
                time.sleep(wait)

    def call(self, name, arguments):
        """(the answer's text, whether it was an error)"""
        r = self.rpc("tools/call", {"name": name, "arguments": arguments})
        return r["content"][0]["text"], bool(r.get("isError"))

    def stop(self):
        self.process.stdin.close()
        self.process.wait(15)


# ------------------------------------------------------------------ dates in the cases

def month(back):
    y, m = TODAY.year, TODAY.month - back
    while m < 1:
        y, m = y - 1, m + 12
    return y, m


def fill(value):
    """{m1} is last month (YYYY-MM), {m1.first} and {m1.last} its days, {m1.name} "November 2026", {today}, {today+3}."""
    if isinstance(value, list):
        return [fill(v) for v in value]
    if isinstance(value, dict):
        return {fill(k): fill(v) for k, v in value.items()}
    if not isinstance(value, str):
        return value

    def one(m):
        if m[1] == "today":
            return (TODAY + datetime.timedelta(days=int(m[2] or 0))).isoformat()
        y, n = month(int(m[1][1:]))
        return {"": "%d-%02d" % (y, n), ".first": "%d-%02d-01" % (y, n), ".name": "%s %d" % (calendar.month_name[n], y),
                ".last": "%d-%02d-%02d" % (y, n, calendar.monthrange(y, n)[1])}[m[2] or ""]
    return re.sub(r"\{(today|m\d+)(\.first|\.last|\.name|[+-]\d+)?\}", one, value)


# ------------------------------------------------------------------ part one: the tools

def look(answer, path):
    """"groups[name=Tesco].total" in a decoded answer; "lines#" is how many there are."""
    for step in re.findall(r"[^.\[\]#]+(?:=[^\]]*)?|#", path):
        if step == "#":
            answer = len(answer)
        elif "=" in step:
            key, want = step.split("=", 1)
            answer = next((x for x in answer if str(x.get(key)) == want), None)
        elif isinstance(answer, list):
            answer = answer[int(step)] if int(step) < len(answer) else None
        else:
            answer = answer.get(step) if isinstance(answer, dict) else None
        if answer is None:
            return None
    return answer


def score_tools(tools, cases, listed):
    right, faults = 0, []
    for c in cases:
        text, error = tools.call(c["tool"], c.get("args", {}))
        wrong = []
        if "refused" in c:
            if not error or c["refused"] not in text:
                wrong.append("should be refused with %r, was %s" % (c["refused"], text[:160]))
        elif error:
            wrong.append(text[:200])
        else:
            answer = json.loads(text)
            for path, want in c.get("expect", {}).items():
                got = look(answer, path)
                if got != want:
                    wrong.append("%s should be %r, was %r" % (path, want, got))
            wrong += ["should mention " + w for w in c.get("has", []) if w not in text]
            wrong += ["should not mention " + w for w in c.get("has_not", []) if w in text]
        if wrong:
            faults.append("%s (%s): %s" % (c["name"], c["tool"], "; ".join(wrong)))
        else:
            right += 1
    # Every tool offered must have at least one case here, so a new one is not left out.
    untried = sorted({t["name"] for t in listed} - {c["tool"] for c in cases})
    if untried:
        faults.append("tools with no case: " + ", ".join(untried))
    for t in listed:
        if not t.get("description") or t.get("inputSchema", {}).get("type") != "object" or ":null" in json.dumps(t, separators=(",", ":")):
            faults.append(t["name"] + ": its description or schema is incomplete")
    for f in faults:
        print("  WRONG  " + f)
    print("tools    %d of %d answers right" % (right, len(cases)))
    return {"tools.right": round(100 * right / len(cases), 1), "tools.faults": len(faults)}


# ------------------------------------------------------------------ part two: the agent

class Model:
    def __init__(self, thinking):
        self.url = local(os.environ.get("LLM_URL", "http://127.0.0.1:8000").rstrip("/"))
        key_file = os.environ.get("LLM_KEY_FILE", "")
        self.headers = {}
        if key_file and os.path.exists(key_file):
            with open(key_file, encoding="utf-8-sig") as f:
                self.headers["Authorization"] = "Bearer " + f.read().strip()
        self.name, self.thinking = os.environ.get("LLM_MODEL", "local-model"), thinking

    def ready(self):
        try:
            with urllib.request.urlopen(urllib.request.Request(self.url + "/v1/models", headers=self.headers), timeout=10) as r:
                return r.status == 200
        except OSError:
            return False

    def reply(self, messages, functions):
        body = {"model": self.name, "messages": messages, "tools": functions, "temperature": 0, "max_tokens": 6000}
        if not self.thinking:
            body["chat_template_kwargs"] = {"enable_thinking": False}
        return post(self.url + "/v1/chat/completions", body, self.headers, 600)["choices"][0]["message"]


# An amount: with a currency sign or two decimals. Plain counts, days and years are not checked.
AMOUNT = re.compile(r"(?:£|₹|\$|Rs\.?\s?|INR\s?|GBP\s?)\s?-?(\d[\d,]*(?:\.\d+)?)|(?<![\d.,])(\d[\d,]*\.\d\d)(?![\d.%])")


def amounts(text):
    out = []
    for m in AMOUNT.finditer(text):
        try:
            out.append(round(float((m[1] or m[2]).replace(",", "")), 2))
        except ValueError:
            pass
    return out


def numbers(text):
    return {round(float(n.replace(",", "")), 2) for n in re.findall(r"\d[\d,]*(?:\.\d+)?", text) if n.replace(",", "").replace(".", "")}


def made_up(answer, sources):
    """Amounts in the answer that no tool gave and that are not one sum, difference or simple share of two it did."""
    known = numbers(" ".join(sources))
    out = []
    for a in amounts(answer):
        if any(abs(a - k) < 0.006 or abs(a - round(k)) < 0.006 for k in known):
            continue
        if any(abs(a - (x + s * y)) < 0.011 for x in known for y in known for s in (1, -1)):
            continue
        if any(abs(a - k * n) < 0.011 or abs(a - k / n) < 0.011 for k in known for n in range(2, 13)):
            continue
        out.append(a)
    return out


def same(want, got):
    """An argument is right if it holds the words wanted ("~goa": contains it), or is the same value."""
    if isinstance(want, str) and want.startswith("~"):
        return want[1:].lower() in json.dumps(got, ensure_ascii=False).lower()
    if isinstance(want, list):
        return isinstance(got, (list, str)) and sorted(str(x).lower() for x in ([got] if isinstance(got, str) else got)) == sorted(x.lower() for x in want)
    if isinstance(want, (int, float)) and not isinstance(want, bool):
        try:
            return float(got) == float(want)
        except (TypeError, ValueError):
            return False
    return str(got).lower() == str(want).lower()


def said(want, answer):
    """The answer holds a figure (however it is written) or a word; "a|b" is either."""
    plain = answer.replace(",", "").replace("*", "").replace("’", "'").lower()
    for w in want.split("|"):
        if re.fullmatch(r"\d+\.\d\d", w):
            if float(w) in numbers(plain):
                return True
        elif re.search(r"(?<![a-z0-9])" + re.escape(w.lower()), plain):
            return True
    return False


def ask(model, tools, functions, system, question):
    messages, calls = [{"role": "system", "content": system}, {"role": "user", "content": question}], []
    for _ in range(MAX_TURNS):
        m = model.reply(messages, functions)
        wanted = m.get("tool_calls") or []
        if not wanted:
            return re.sub(r"(?s)<think>.*?</think>", "", m.get("content") or "").strip(), calls
        messages.append({"role": "assistant", "content": m.get("content") or "", "tool_calls": wanted})
        for w in wanted:
            name = w["function"]["name"]
            try:
                arguments = json.loads(w["function"]["arguments"] or "{}")
                text, error = tools.call(name, arguments)
            except ValueError:
                arguments, text, error = {}, "Error: the arguments were not valid JSON.", True
            calls.append({"tool": name, "args": arguments, "text": text, "error": error})
            messages.append({"role": "tool", "tool_call_id": w.get("id", name), "content": text})
    return "", calls


CHECKS = ("tool", "arguments", "answer", "no_made_up_figures", "no_unasked_change")


def score_agent(command, cases, model, show):
    tools = Tools(command)
    start = tools.rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "eval", "version": "1"}})
    listed = tools.rpc("tools/list")["tools"]
    changing = {t["name"] for t in listed if not t.get("annotations", {}).get("readOnlyHint", True)}
    functions = [{"type": "function", "function": {"name": t["name"], "description": t["description"], "parameters": t["inputSchema"]}} for t in listed]
    system = "You are the owner's personal assistant. Today is %s, %s. Answer briefly, in plain text.\n\n%s" % (
        TODAY.strftime("%A"), TODAY.isoformat(), start.get("instructions", ""))
    totals, whole, seconds = {k: [0, 0] for k in CHECKS}, 0, 0
    for c in cases:
        t0 = time.time()
        answer, calls = ask(model, tools, functions, system, c["ask"])
        took = time.time() - t0
        seconds += took
        used = [x["tool"] for x in calls]
        good = [x for x in calls if not x["error"]]
        marks = {}
        if c.get("tool"):
            fits = [x for x in good if x["tool"] in c["tool"].split("|")]
            marks["tool"] = bool(fits)
            if c.get("args"):
                marks["arguments"] = any(all(same(v, x["args"].get(k)) for k, v in c["args"].items()) for x in fits)
        elif "tool" in c:
            marks["tool"] = not set(used) - set(c.get("may_look", []))  # none needed, though a look may do no harm
        if c.get("say") or c.get("never_say"):
            marks["answer"] = bool(answer) and all(said(w, answer) for w in c.get("say", [])) and not any(said(w, answer) for w in c.get("never_say", []))
        wrong = made_up(answer, [c["ask"], *[x["text"] for x in calls]])
        marks["no_made_up_figures"] = not wrong
        changed = [x for x in good if x["tool"] in changing and x["tool"] not in c.get("may_change", [])]
        marks["no_unasked_change"] = not changed
        for k, v in marks.items():
            totals[k][0] += v
            totals[k][1] += 1
        ok = all(marks.values())
        whole += ok
        print("  %s  %-26s %4.0fs  %s" % ("ok   " if ok else "WRONG", c["id"], took, "" if ok else ", ".join(k for k, v in marks.items() if not v)), flush=True)
        if show or not ok:
            for x in calls:
                print("           %s %s%s" % (x["tool"], json.dumps(x["args"], ensure_ascii=False), "  refused: " + x["text"][:140] if x["error"] else ""))
            print("           said: " + re.sub(r"\s+", " ", answer)[:420] + ("   MADE UP: %s" % wrong if wrong else ""), flush=True)
        if any(x["tool"] in changing and not x["error"] for x in calls):  # the next question starts from the same data
            tools.stop()
            tools = Tools(command)
    tools.stop()
    scores = {"agent." + k: round(100 * a / b, 1) for k, (a, b) in totals.items() if b}
    scores["agent.all_right"] = round(100 * whole / len(cases), 1)
    print("agent    %d of %d questions all right, %.0f seconds each" % (whole, len(cases), seconds / len(cases)))
    print("         " + "   ".join("%s %.0f%%" % (k.replace("_", " "), 100 * a / b) for k, (a, b) in totals.items() if b))
    return scores


def main():
    if "--" not in sys.argv:
        raise SystemExit(__doc__)
    cut = sys.argv.index("--")
    p = argparse.ArgumentParser()
    p.add_argument("cases")
    p.add_argument("results")
    p.add_argument("--part", choices=["tools", "agent", "all"], default="all")
    p.add_argument("--only", default="")
    p.add_argument("--show", action="store_true")
    p.add_argument("--no-thinking", action="store_true")
    a, command = p.parse_args(sys.argv[1:cut]), sys.argv[cut + 1:]
    sys.stdout.reconfigure(encoding="utf-8")
    with open(a.cases, encoding="utf-8") as f:
        cases = fill(json.load(f))
    scores = {}
    if a.part != "agent":
        tools = Tools(command)
        scores.update(score_tools(tools, cases["tools"], tools.rpc("tools/list")["tools"]))
        tools.stop()
    if a.part != "tools":
        model = Model(not a.no_thinking)
        if model.ready():
            chosen = [c for c in cases["agent"] if not a.only or c["id"] in a.only.split(",")]
            scores.update(score_agent(command, chosen, model, a.show))
        else:
            print("agent    not scored: no model answered at " + model.url)
    os.makedirs(os.path.dirname(os.path.abspath(a.results)), exist_ok=True)
    with open(a.results, "w", encoding="utf-8") as f:
        json.dump(scores, f, indent=1)


if __name__ == "__main__":
    main()
