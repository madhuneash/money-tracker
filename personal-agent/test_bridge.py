"""Tests the bridge with this computer's Python against a stand-in Money tracker on 127.0.0.1.

No real data and no Money tracker needed. Run:  python3 personal-agent/test_bridge.py
"""
import json
import re
import os
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

BRIDGE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "money_tracker_bridge.py")
TOKEN = "t" * 40
seen = []
sessions = []


class FakeTracker(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        seen.append((self.path, self.headers.get("Authorization") == "Bearer " + TOKEN))
        sessions.append(self.headers.get("X-Agent-Session"))
        if body.get("id") is None:
            self.send_response(202); self.end_headers(); return
        result = {"tools": [{"name": "list_categories"}]} if body["method"] == "tools/list" else {}
        data = json.dumps({"jsonrpc": "2.0", "id": body["id"], "result": result}).encode()
        self.send_response(200); self.send_header("Content-Length", str(len(data))); self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


server = HTTPServer(("127.0.0.1", 0), FakeTracker)
threading.Thread(target=server.serve_forever, daemon=True).start()
port = server.server_address[1]

tmp = tempfile.mkdtemp()
token_file, config = os.path.join(tmp, "token"), os.path.join(tmp, "config.yaml")
open(token_file, "w").write(TOKEN)
open(config, "w").write("model:\n  default: local-model\n  base_url: http://127.0.0.1:8000/v1\n")

msgs = "\n".join(json.dumps(m) for m in [
    {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "t", "version": "1"}}},
    {"jsonrpc": "2.0", "method": "notifications/initialized"},
    {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
]) + "\n"


def run(**env):
    e = {**os.environ, "MONEY_TRACKER_TOKEN_FILE": token_file, "AGENT_CONFIG": config, **env}
    out = subprocess.run([sys.executable, "-I", BRIDGE], input=msgs, capture_output=True, text=True, env=e, timeout=30).stdout
    return [json.loads(l) for l in out.splitlines() if l.strip()]


def tools(replies):
    return next((len(r["result"]["tools"]) for r in replies if r.get("id") == 2 and "result" in r), None)


ok = True
def check(what, cond):
    global ok
    ok &= bool(cond)
    print(("PASS " if cond else "FAIL ") + what)

r = run(MONEY_TRACKER_PORT=str(port))
check("no WSL: connects to 127.0.0.1 by itself and gets the tools", tools(r) == 1)
check("the token is sent, to /mcp", seen and all(p == "/mcp" and auth for p, auth in seen))
check("one made-up session id for the run", len(set(sessions)) == 1 and re.fullmatch(r"bridge-[0-9a-f]{12}", sessions[0]))

sessions.clear()
run(MONEY_TRACKER_PORT=str(port), AGENT_SESSION_ID="zeus-phone-1")
check("AGENT_SESSION_ID names the session", set(sessions) == {"zeus-phone-1"})
sessions.clear()
run(MONEY_TRACKER_PORT=str(port), AGENT_SESSION_ID="bad id; X-Evil: 1")
check("an odd AGENT_SESSION_ID is not passed on", sessions and all(s.startswith("bridge-") for s in sessions))

seen.clear()
r = run(MONEY_TRACKER_URL=f"http://localhost:{port}/mcp")
check("MONEY_TRACKER_URL to this computer works", tools(r) == 1 and seen)

for bad in ("https://example.com/mcp", "http://8.8.8.8:8431/mcp", "ftp://127.0.0.1/mcp"):
    seen.clear()
    r = run(MONEY_TRACKER_URL=bad)
    check(f"MONEY_TRACKER_URL={bad} switches the tools off, nothing sent", tools(r) == 0 and not seen)

open(config, "w").write("model:\n  provider: openrouter\n")
seen.clear()
r = run(MONEY_TRACKER_PORT=str(port))
check("a cloud model in the agent's config still switches the tools off", tools(r) == 0 and not seen)

server.shutdown()
sys.exit(0 if ok else 1)
