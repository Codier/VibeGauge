# Deploy — bridge + tunnel

Two `systemd` units keep the bridge and (optionally) a public tunnel alive.
These are **templates** — edit `YOUR_USER` and the `ExecStart` paths first.

- `ai-usage-bridge.service` → runs `bridge/bridge.py` on `127.0.0.1:8787`
- `ai-usage-tunnel.service` → `cloudflared` **quick tunnel** exposing it publicly

## Install

```bash
sudo cp deploy/ai-usage-bridge.service deploy/ai-usage-tunnel.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now ai-usage-bridge.service ai-usage-tunnel.service
```

## Current quick-tunnel URL

```bash
./tunnel-url.sh   # greps journald for the current *.trycloudflare.com URL
```

⚠️ **Quick-tunnel caveat:** the URL is random and **changes whenever the tunnel
restarts** (crash, reboot, redeploy). For a permanent URL, register a domain and
switch to a Cloudflare *named* tunnel — no app changes, just a stable hostname.
Re-read the URL with `tunnel-url.sh` and update the widget's endpoint if it changed.

## Auth

`GET /usage` requires `Authorization: Bearer <token>`. The token comes from
`$USAGE_STATE_DIR/.bridge_token` (default `~/.ai-usage-gauge/.bridge_token`) or the
`USAGE_BRIDGE_TOKEN` env var. Never commit it.
