#!/usr/bin/env python3
"""
Limits bridge — normalized /usage endpoint for the Android widget.

Serves one JSON blob with Claude / Codex / DeepSeek limits, reusing the CLI
credentials already on this box. Zero external deps (stdlib only).

    GET /usage    Authorization: Bearer <token from state/.limits_bridge_token>
    GET /health   (no auth)

Each provider is isolated: if one source fails, its key is null and the rest
still return. Upstream results cached ~60s so redraws don't hammer providers.
"""
import json, os, time, threading, base64, hmac
from datetime import datetime
import urllib.request, urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOME = os.path.expanduser("~")

# All paths are overridable via env so the bridge isn't tied to any one host.
# Defaults match a standard CLI install.
STATE = os.environ.get("USAGE_STATE_DIR", os.path.join(HOME, ".ai-usage-gauge"))

CLAUDE_CREDS = os.environ.get(
    "CLAUDE_CREDS", os.path.join(HOME, ".claude", ".credentials.json"))
CODEX_AUTH = os.environ.get(
    "CODEX_AUTH", os.path.join(HOME, ".codex", "auth.json"))
DEEPSEEK_KEY_FILE = os.environ.get(
    "DEEPSEEK_KEY_FILE", os.path.join(STATE, ".deepseek_key"))
FACTORY_KEY_FILE = os.environ.get(
    "FACTORY_KEY_FILE", os.path.join(STATE, ".factory_key"))
# Which Factory model bucket to surface: "standard" (premium) or "core".
FACTORY_TIER = os.environ.get("FACTORY_TIER", "standard")
BRIDGE_TOKEN_FILE = os.environ.get(
    "BRIDGE_TOKEN_FILE", os.path.join(STATE, ".bridge_token"))

# DeepSeek key may also be supplied directly via env.
DEEPSEEK_KEY_ENV = os.environ.get("DEEPSEEK_API_KEY")
# Factory (Droid) key may also be supplied directly via env.
FACTORY_KEY_ENV = os.environ.get("FACTORY_API_KEY")
# Bridge bearer token may be supplied directly via env.
BRIDGE_TOKEN_ENV = os.environ.get("USAGE_BRIDGE_TOKEN")

# Public OAuth client ids (used only for token refresh).
CLAUDE_CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"

CACHE_TTL = 60  # seconds
# How long a provider's last-good value may be reused after live fetches start
# failing. Past this, we return null (widget shows "—") rather than a frozen,
# confidently-wrong number (e.g. a stale 88% from a previous 5-hour window).
LAST_GOOD_MAX_AGE = int(os.environ.get("USAGE_LAST_GOOD_MAX_AGE", "600"))
PORT = int(os.environ.get("LIMITS_BRIDGE_PORT", "8787"))

_cache = {"at": 0, "data": None}
_lock = threading.Lock()


def _http(method, url, headers=None, data=None, timeout=30):
    req = urllib.request.Request(url, data=data, method=method, headers=headers or {})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, dict(r.headers), r.read()


def _read_token_file(path):
    with open(path) as f:
        return f.read().strip()


# ---------------------------------------------------------------- Claude
def _claude_refresh_if_needed(creds):
    o = creds["claudeAiOauth"]
    if o.get("expiresAt", 0) / 1000 > time.time() + 120:
        return o["accessToken"]
    body = json.dumps({
        "grant_type": "refresh_token",
        "refresh_token": o["refreshToken"],
        "client_id": CLAUDE_CLIENT_ID,
    }).encode()
    st, _, raw = _http("POST", "https://console.anthropic.com/v1/oauth/token",
                       {"Content-Type": "application/json"}, body)
    tok = json.loads(raw)
    o["accessToken"] = tok["access_token"]
    if tok.get("refresh_token"):
        o["refreshToken"] = tok["refresh_token"]
    o["expiresAt"] = int((time.time() + tok.get("expires_in", 3600)) * 1000)
    with open(CLAUDE_CREDS, "w") as f:
        json.dump(creds, f)
    return o["accessToken"]


def _fetch_claude_raw():
    with open(CLAUDE_CREDS) as f:
        creds = json.load(f)
    at = _claude_refresh_if_needed(creds)
    st, _, raw = _http("GET", "https://api.anthropic.com/api/oauth/usage",
                       {"Authorization": f"Bearer {at}",
                        "anthropic-beta": "oauth-2025-04-20"})
    return json.loads(raw)


def _claude_weekly_scoped(d):
    # The top-level seven_day_opus/seven_day_sonnet/etc keys are decoys (always null).
    # The real per-model weekly cap (Anthropic's own panel shows it as a "Fable" sub-row
    # under "Weekly limits") lives in the `limits` array as a "weekly_scoped" entry,
    # which also carries the model's display name directly -- confirmed via
    # `bridge.py --diagnose-claude` against a live response.
    return next((l for l in d.get("limits") or [] if l.get("kind") == "weekly_scoped"), None)


def fetch_claude():
    d = _fetch_claude_raw()

    def win(key):
        w = d.get(key) or {}
        return {"pct": round(w.get("utilization", 0)),
                "resets_at": w.get("resets_at")}

    out = {"five_hour": win("five_hour"), "weekly": win("seven_day")}
    scoped = _claude_weekly_scoped(d)
    if scoped:
        out["weekly_model"] = {
            "pct": round(scoped.get("percent", 0)),
            "resets_at": scoped.get("resets_at"),
            "label": ((scoped.get("scope") or {}).get("model") or {}).get("display_name"),
        }
    return out


# ---------------------------------------------------------------- Codex
def _codex_refresh_if_needed(auth):
    at = auth["tokens"]["access_token"]
    payload = at.split(".")[1]
    payload += "=" * (-len(payload) % 4)
    exp = json.loads(base64.urlsafe_b64decode(payload)).get("exp", 0)
    if exp > time.time() + 300:
        return at
    body = json.dumps({
        "grant_type": "refresh_token",
        "refresh_token": auth["tokens"]["refresh_token"],
        "client_id": "app_EMoamEEZ73f0CkXaXp7hrann",  # codex CLI public client
    }).encode()
    st, _, raw = _http("POST", "https://auth.openai.com/oauth/token",
                       {"Content-Type": "application/json"}, body)
    tok = json.loads(raw)
    auth["tokens"]["access_token"] = tok["access_token"]
    if tok.get("refresh_token"):
        auth["tokens"]["refresh_token"] = tok["refresh_token"]
    if tok.get("id_token"):
        auth["tokens"]["id_token"] = tok["id_token"]
    auth["last_refresh"] = time.strftime("%Y-%m-%dT%H:%M:%S.000000Z", time.gmtime())
    with open(CODEX_AUTH, "w") as f:
        json.dump(auth, f)
    return auth["tokens"]["access_token"]


def parse_codex_limits(headers):
    """Normalize Codex quota headers by their reported duration.

    OpenAI historically used a five-hour primary window and weekly secondary
    window. With the temporary five-hour-limit removal, the active 10,080-minute
    weekly window is instead returned as primary, so header position is not a
    stable semantic contract.
    """
    def num(key):
        value = headers.get(key)
        return round(float(value)) if value not in (None, "") else None

    def reset_iso(key):
        value = headers.get(key)
        if not value:
            return None
        return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(int(float(value))))

    def window(name):
        return {
            "pct": num(f"x-codex-{name}-used-percent"),
            "resets_at": reset_iso(f"x-codex-{name}-reset-at"),
            "window_minutes": num(f"x-codex-{name}-window-minutes"),
        }

    empty = {"pct": None, "resets_at": None, "window_minutes": None}
    five_hour, weekly = empty.copy(), empty.copy()
    unmatched = []
    for candidate in (window("primary"), window("secondary")):
        minutes = candidate["window_minutes"]
        if candidate["pct"] is None or minutes is None or minutes <= 0:
            continue
        if minutes <= 12 * 60:
            five_hour = candidate
        elif minutes >= 24 * 60:
            weekly = candidate
        else:
            unmatched.append(candidate)

    # Preserve the previous primary/secondary interpretation for an unexpected
    # future duration rather than silently dropping an active quota window.
    for candidate in unmatched:
        if five_hour["pct"] is None:
            five_hour = candidate
        elif weekly["pct"] is None:
            weekly = candidate

    return {"five_hour": five_hour, "weekly": weekly}


def fetch_codex():
    with open(CODEX_AUTH) as f:
        auth = json.load(f)
    at = _codex_refresh_if_needed(auth)
    acct = auth["tokens"]["account_id"]
    body = json.dumps({
        "model": "gpt-5.5",
        "instructions": "be brief",
        "input": [{"type": "message", "role": "user",
                   "content": [{"type": "input_text", "text": "hi"}]}],
        "stream": True, "store": False,
    }).encode()
    req = urllib.request.Request(
        "https://chatgpt.com/backend-api/codex/responses", data=body, method="POST",
        headers={"Authorization": f"Bearer {at}", "chatgpt-account-id": acct,
                 "OpenAI-Beta": "responses=experimental",
                 "Content-Type": "application/json", "originator": "codex_cli_rs"})
    with urllib.request.urlopen(req, timeout=30) as r:
        h = {k.lower(): v for k, v in r.headers.items()}
        r.read(64)  # abort generation immediately; we only wanted the headers

    limits = parse_codex_limits(h)
    limits["plan"] = h.get("x-codex-plan-type")
    return limits


# ---------------------------------------------------------------- DeepSeek
def fetch_deepseek():
    key = DEEPSEEK_KEY_ENV or _read_token_file(DEEPSEEK_KEY_FILE)
    st, _, raw = _http("GET", "https://api.deepseek.com/user/balance",
                       {"Authorization": f"Bearer {key}",
                        "Accept": "application/json"})
    d = json.loads(raw)
    infos = d.get("balance_infos") or [{}]
    b = infos[0]
    return {
        "available": d.get("is_available"),
        "currency": b.get("currency"),
        "balance": float(b.get("total_balance", 0) or 0),
        "granted": float(b.get("granted_balance", 0) or 0),
        "topped_up": float(b.get("topped_up_balance", 0) or 0),
    }


# ---------------------------------------------------------------- Factory (Droid)
def normalize_factory_window(window, now_epoch=None):
    """Clear an expired Factory window instead of forwarding stale quota data."""
    window = window or {}
    pct = window.get("usedPercent")
    reset_at = window.get("windowEnd")
    if reset_at:
        try:
            reset_epoch = datetime.fromisoformat(reset_at.replace("Z", "+00:00")).timestamp()
        except ValueError:
            reset_epoch = None
        if reset_epoch is not None and reset_epoch <= (now_epoch or time.time()):
            return {"pct": 0, "resets_at": None}
    return {
        "pct": int(round(pct)) if pct is not None else None,
        "resets_at": reset_at,
    }


def fetch_factory():
    key = FACTORY_KEY_ENV or _read_token_file(FACTORY_KEY_FILE)
    st, _, raw = _http("GET", "https://api.factory.ai/api/billing/limits",
                       {"Authorization": f"Bearer {key}",
                        "Accept": "application/json"})
    d = json.loads(raw)
    limits = d.get("limits") or {}

    def win(w):
        return normalize_factory_window(w)

    def tier_block(name):
        t = limits.get(name) or {}
        return {"five_hour": win(t.get("fiveHour")), "weekly": win(t.get("weekly"))}

    # The Factory billing endpoint already returns both the "standard" and "core"
    # buckets in one response -- no second request needed. Both are surfaced so
    # the web UI can auto-flip to Core once Standard is exhausted, and back once
    # Standard has headroom again, instead of the bridge hardcoding one tier.
    standard = tier_block("standard")
    core = tier_block("core")
    return {
        "five_hour": standard["five_hour"],
        "weekly": standard["weekly"],
        "tier": FACTORY_TIER,
        "standard": standard,
        "core": core,
    }


PROVIDERS = {"claude": fetch_claude, "codex": fetch_codex,
             "droid": fetch_factory, "deepseek": fetch_deepseek}


_last_good = {}  # name -> {"value": payload, "at": epoch} — survives transient blips

# Where per-provider fetch failures get logged (so intermittent Claude blips are
# captured with the real error instead of guessed at).
ERROR_LOG = os.environ.get(
    "BRIDGE_ERROR_LOG", os.path.join(STATE, "bridge-errors.log"))
FETCH_ATTEMPTS = int(os.environ.get("BRIDGE_FETCH_ATTEMPTS", "3"))


def _log_err(name, attempt, exc):
    try:
        with open(ERROR_LOG, "a") as f:
            ts = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
            detail = getattr(exc, "read", None)
            body = ""
            if callable(detail):
                try:
                    body = " body=" + detail()[:200].decode("utf-8", "replace")
                except Exception:
                    body = ""
            code = getattr(exc, "code", "")
            f.write(f"{ts} {name} attempt{attempt}: {type(exc).__name__}: {exc} "
                    f"code={code}{body}\n")
    except Exception:
        pass  # logging must never break a fetch


def _fetch_with_retry(name, fn):
    """Retry a provider fetch a few times (rides out a transient API/OAuth blip),
    logging every failure. Raises the last exception if all attempts fail."""
    last = None
    for i in range(1, FETCH_ATTEMPTS + 1):
        try:
            return fn()
        except Exception as e:
            last = e
            _log_err(name, i, e)
            if i < FETCH_ATTEMPTS:
                time.sleep(0.8 * i)
    raise last


def build_usage():
    out = {"fetched_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
    now = time.time()
    for name, fn in PROVIDERS.items():
        try:
            val = _fetch_with_retry(name, fn)
            out[name] = val
            _last_good[name] = {"value": val, "at": now}
        except Exception as e:
            # A single failed fetch shouldn't blank the provider — fall back to the
            # last good value (flagged stale) IF it's still fresh enough. Past
            # LAST_GOOD_MAX_AGE we'd rather show nothing than a frozen wrong number:
            # a stale value keeps its old resets_at, which the widget renders as
            # "now" once elapsed — the exact "88% / now" bug we saw.
            lg = _last_good.get(name)
            age = now - lg["at"] if lg else None
            if lg and age < LAST_GOOD_MAX_AGE:
                out[name] = lg["value"]
                out.setdefault("stale", {})[name] = f"{type(e).__name__}: {e} (age {int(age)}s)"
            else:
                out[name] = None
                out.setdefault("errors", {})[name] = f"{type(e).__name__}: {e}"
    return out


def get_usage_cached():
    with _lock:
        if _cache["data"] and time.time() - _cache["at"] < CACHE_TTL:
            return _cache["data"]
        data = build_usage()
        _cache.update(at=time.time(), data=data)
        return data


class Handler(BaseHTTPRequestHandler):
    # CORS: lets a local/static HTML page (origin "null" for file://, or any host)
    # call this bridge directly from browser JS. "*" is fine here — the bearer
    # token is a custom header, not a cookie/credential, so wildcard origin is safe.
    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
        self.send_header("Access-Control-Allow-Methods", "GET, OPTIONS")

    def _send(self, code, obj):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self._cors()
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_OPTIONS(self):
        # CORS preflight — the browser sends this before a request carrying a
        # custom Authorization header. No body, just the allow-headers.
        self.send_response(204)
        self._cors()
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        if self.path.split("?")[0] == "/health":
            return self._send(200, {"ok": True})
        if self.path.split("?")[0] != "/usage":
            return self._send(404, {"error": "not found"})
        expected = BRIDGE_TOKEN_ENV or _read_token_file(BRIDGE_TOKEN_FILE)
        supplied = self.headers.get("Authorization", "")
        # hmac.compare_digest: constant-time comparison, no timing side channel.
        if not hmac.compare_digest(supplied, f"Bearer {expected}"):
            return self._send(401, {"error": "unauthorized"})
        self._send(200, get_usage_cached())

    def log_message(self, *a):
        pass  # quiet


if __name__ == "__main__":
    import sys
    if "--diagnose-claude" in sys.argv:
        # One-off: dump the raw Anthropic /api/oauth/usage response and show whether
        # _claude_weekly_scoped() finds a per-model weekly window in it.
        d = _fetch_claude_raw()
        print(json.dumps(d, indent=2))
        print("\ndetected weekly_scoped entry:", _claude_weekly_scoped(d) or "(none found)")
        sys.exit(0)
    print(f"limits-bridge on :{PORT}  (GET /usage, /health)")
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
