#!/usr/bin/env bash
# Runs after the quick tunnel (re)starts: waits for cloudflared to print its URL,
# records it, and — if it changed — runs your notify command with the new URL.
# Wired as ExecStartPost on the tunnel unit so URL churn is self-announcing.
#
# Configure via env (e.g. Environment= lines in the systemd unit):
#   TUNNEL_SERVICE   systemd unit to read the journal of (default limits-tunnel.service)
#   TUNNEL_URL_FILE  where to record the current URL (default ~/.ai-usage-gauge/.tunnel_url)
#   NOTIFY_CMD       command to run on change; the URL is appended as the last arg.
#                    Examples: a script that emails you, posts to Slack/Discord/Telegram,
#                    or `ntfy publish my-topic`. Unset = just record the URL silently.
set -u
SERVICE="${TUNNEL_SERVICE:-limits-tunnel.service}"
STATE_FILE="${TUNNEL_URL_FILE:-$HOME/.ai-usage-gauge/.tunnel_url}"
NOTIFY_CMD="${NOTIFY_CMD:-}"

sleep 10  # let cloudflared establish + log the URL
NEW="$(journalctl -u "$SERVICE" --no-pager 2>/dev/null | grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' | tail -1)"
[ -z "$NEW" ] && exit 0

OLD="$(cat "$STATE_FILE" 2>/dev/null || true)"
mkdir -p "$(dirname "$STATE_FILE")"
printf '%s\n' "$NEW" > "$STATE_FILE"
if [ "$NEW" != "$OLD" ] && [ -n "$NOTIFY_CMD" ]; then
  $NOTIFY_CMD "AI Usage Gauge tunnel URL changed. Update the widget's Bridge URL to: $NEW" \
    >/dev/null 2>&1 || true
fi
