#!/usr/bin/env bash
# Cron watcher: if the cloudflared quick-tunnel URL changed, run your notify command
# with the new URL. Idempotent — only fires on change, and only once the new URL
# actually serves authenticated traffic (avoids mid-restart noise).
#
# Configure via env (or a wrapper script that exports these before calling this one):
#   TUNNEL_SERVICE   systemd unit to read the journal of (default limits-tunnel.service)
#   USAGE_STATE_DIR  state dir (default ~/.ai-usage-gauge) — stores .tunnel_url,
#                    .tunnel_url_announced, and reads .bridge_token for the probe
#   NOTIFY_CMD       command to run on change; the message is appended as the last arg.
#                    Unset = just record the URL silently.
set -u

SERVICE="${TUNNEL_SERVICE:-limits-tunnel.service}"
STATE="${USAGE_STATE_DIR:-$HOME/.ai-usage-gauge}"
ANNOUNCED="$STATE/.tunnel_url_announced"
LIVE="$STATE/.tunnel_url"
TOKEN_FILE="$STATE/.bridge_token"
NOTIFY_CMD="${NOTIFY_CMD:-}"

# current URL from the tunnel's journal (user must be able to read the unit's journal,
# e.g. be in the adm/systemd-journal group — no sudo needed then)
CURRENT="$(journalctl -u "$SERVICE" --no-pager 2>/dev/null | grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' | tail -1)"
[ -z "$CURRENT" ] && exit 0

LAST="$(cat "$ANNOUNCED" 2>/dev/null || true)"
[ "$CURRENT" = "$LAST" ] && exit 0   # unchanged → nothing to do

# verify the new URL actually serves before announcing (avoid mid-restart noise)
TOKEN="$(cat "$TOKEN_FILE" 2>/dev/null)"
code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 -H "Authorization: Bearer $TOKEN" "$CURRENT/usage")"
[ "$code" != "200" ] && exit 0

mkdir -p "$STATE"
printf '%s\n' "$CURRENT" > "$LIVE"
printf '%s\n' "$CURRENT" > "$ANNOUNCED"

[ -n "$NOTIFY_CMD" ] && $NOTIFY_CMD "AI Usage Gauge — the tunnel URL changed. Update the widget's Bridge URL to: $CURRENT (open the app → paste → Save & refresh)" >/dev/null 2>&1 || true
