#!/usr/bin/env bash
# Print the current cloudflared quick-tunnel public URL (changes on tunnel restart).
# Pass the systemd unit name if yours differs from the default.
SERVICE="${1:-ai-usage-tunnel.service}"
sudo journalctl -u "$SERVICE" --no-pager 2>/dev/null \
  | grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' | tail -1
