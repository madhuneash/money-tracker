#!/usr/bin/env python3
"""Money tracker tools for a personal agent (any agent harness that runs stdio MCP servers).

A stdio MCP server that the agent starts. It passes each message to the read-only endpoint the
Money tracker serves, so the agent never needs access to the Money tracker's files.

- Where: inside WSL, Windows is found as WSL's default gateway each time (that address can change
  after a reboot). Anywhere else (Windows, macOS, Linux) it is this computer, 127.0.0.1, for a Money
  tracker set to personal-agent.listen=local. MONEY_TRACKER_URL overrides both, e.g.
  http://127.0.0.1:8431/mcp; it must be plain http to this computer or a private address, as the
  Money tracker never listens anywhere else.
- The token is read from ~/.personal-agent/money-tracker/token (readable only by this account),
  or the file named by MONEY_TRACKER_TOKEN_FILE.
- Local model only: if the agent's config (~/.personal-agent/config.yaml, or AGENT_CONFIG) names a
  cloud model service on any active line, no tools are offered at all, so spending details cannot
  reach a cloud model. This guards against accidents; the token and the local-only address are the
  real protections.

Standard library only.
"""
import ipaddress
import json
import os
import re
import socket
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

HOME = os.path.expanduser("~")
TOKEN_FILE = os.environ.get("MONEY_TRACKER_TOKEN_FILE") or os.path.join(HOME, ".personal-agent", "money-tracker", "token")
CONFIG = os.environ.get("AGENT_CONFIG") or os.path.join(HOME, ".personal-agent", "config.yaml")
PORT = int(os.environ.get("MONEY_TRACKER_PORT", "8431"))  # personal-agent.port in money-tracker.properties
CLOUD = re.compile(
    r"^\s*-?\s*[A-Za-z_]*(provider|providers|model|base_url)\s*:\s*[\"']?[^#\n]*?"
    r"(openrouter|anthropic|openai|gemini|googleapis|nous|deepinfra|copilot|mistral|groq|together|x\.ai|xai|cohere|perplexity|fireworks|azure)",
    re.IGNORECASE,
)


def cloud_named():
    """A reason to refuse, or None when every active model setting is local."""
    try:
        with open(CONFIG, encoding="utf-8") as f:
            lines = f.read().splitlines()
    except OSError:
        return "the agent's settings could not be read"
    for line in lines:
        active = line.split("#", 1)[0]  # comments are examples, not settings
        if active.strip() and CLOUD.search(active):
            return "the agent's settings name a cloud model service"
    return None


URL = os.environ.get("MONEY_TRACKER_URL", "").strip()


def in_wsl():
    """True inside WSL, where the Money tracker is on the Windows side of the network."""
    try:
        with open("/proc/version", encoding="utf-8") as f:
            return "microsoft" in f.read().lower()
    except OSError:
        return False


def url_problem():
    """A reason to refuse MONEY_TRACKER_URL, or None when it is unset or acceptable."""
    if not URL:
        return None
    parts = urllib.parse.urlsplit(URL)
    host = parts.hostname or ""
    try:
        local = host == "localhost" or ipaddress.ip_address(host).is_loopback or ipaddress.ip_address(host).is_private
    except ValueError:
        local = False
    if parts.scheme != "http" or not local:
        return "MONEY_TRACKER_URL must be http:// to this computer or a private address"
    return None


def endpoint():
    if URL:
        return URL
    host = windows_host() if in_wsl() else "127.0.0.1"
    return "http://%s:%d/mcp" % (host, PORT)


def windows_host():
    with open("/proc/net/route") as f:
        for row in f.read().splitlines()[1:]:
            fields = row.split()
            if len(fields) > 2 and fields[1] == "00000000":
                return socket.inet_ntoa(struct.pack("<L", int(fields[2], 16)))
    raise OSError("no default route")


def reply(message):
    sys.stdout.write(json.dumps(message, separators=(",", ":")) + "\n")
    sys.stdout.flush()


def error(msg_id, text, code=-32000):
    return {"jsonrpc": "2.0", "id": msg_id, "error": {"code": code, "message": text}}


def refusing(message, why):
    """Answers locally while tools are switched off, so the agent still starts cleanly."""
    method, msg_id = message.get("method"), message.get("id")
    if msg_id is None:
        return None
    if method == "initialize":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {
            "protocolVersion": message.get("params", {}).get("protocolVersion", "2025-06-18"),
            "capabilities": {"tools": {}}, "serverInfo": {"name": "money-tracker", "version": "1"},
            "instructions": "Money tracker tools are off: " + why + "."}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {"tools": []}}
    if method == "ping":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {}}
    return error(msg_id, "Money tracker tools are off: " + why + ".")


def session_id():
    """Names this agent session in the Money tracker's audit log: AGENT_SESSION_ID if it is a plain short id,
    otherwise one made up for this run of the bridge. Never a secret."""
    given = os.environ.get("AGENT_SESSION_ID", "").strip()
    return given if re.fullmatch(r"[A-Za-z0-9._:-]{1,64}", given) else "bridge-" + uuid.uuid4().hex[:12]


SESSION = session_id()


def forward(message, token):
    data = json.dumps(message).encode()
    request = urllib.request.Request(
        endpoint(), data=data, method="POST",
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + token, "X-Agent-Session": SESSION})
    try:
        with urllib.request.urlopen(request, timeout=30) as r:
            body = r.read()
            return json.loads(body) if body else None
    except urllib.error.HTTPError as e:
        if message.get("id") is None:
            return None
        text = {401: "the Money tracker refused the token; run the setup again",
                429: "too many requests; wait a minute"}.get(e.code, "the Money tracker replied with error %d" % e.code)
        return error(message.get("id"), text)
    except (OSError, ValueError):
        if message.get("id") is None:
            return None
        return error(message.get("id"), "the Money tracker is not running, or its agent tools are not set up "
                                        "to listen where this bridge looks (see docs/ASSISTANT.md)")


def main():
    try:
        with open(TOKEN_FILE, encoding="utf-8") as f:
            token = f.read().strip()
    except OSError:
        token = ""
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except ValueError:
            reply(error(None, "Parse error", -32700))
            continue
        if not isinstance(message, dict):
            reply(error(None, "Batches are not supported", -32600))
            continue
        why = cloud_named() or (None if len(token) >= 32 else "the token is missing") or url_problem()
        answer = refusing(message, why) if why else forward(message, token)
        if answer is not None:
            reply(answer)


if __name__ == "__main__":
    main()
