#!/usr/bin/env bash
# Run interactively as the VPS owner from an authenticated clone.
set -euo pipefail
umask 077
cd "$(dirname "$(readlink -f "$0")")/.."
for cmd in python3 systemctl tailscale curl runuser id useradd install; do
  command -v "$cmd" >/dev/null || { echo "Missing prerequisite: $cmd"; exit 1; }
done
[[ $(id -u) = 0 ]] || { echo "Run with sudo bash gateway/install-private.sh"; exit 1; }
[[ -t 0 && -t 1 ]] || { echo "Use an interactive SSH terminal, not CI."; exit 1; }
# Preserve existing Serve ports, but refuse occupied HTTPS 443 or public Funnel.
tailscale status --json | python3 -c 'import json,sys; p=json.load(sys.stdin); assert p.get("BackendState")=="Running","Tailscale not connected"; assert p["Self"].get("DNSName","").endswith(".ts.net."),"MagicDNS not ready"'
tailscale serve status --json | python3 -c 'import json,sys; p=json.load(sys.stdin) or {}; assert not any((p.get("AllowFunnel") or {}).values()),"Public Funnel active; stop and inspect"; assert "443" not in (p.get("TCP") or {}),"Serve port 443 already occupied"; assert not any(str(k).rsplit(":",1)[-1]=="443" for k in (p.get("Web") or {})),"HTTPS port 443 already occupied"; assert not p.get("Services"),"Existing Services config requires inspection"; assert not p.get("Foreground"),"Foreground Serve config requires inspection"'
[[ ! -e /etc/systemd/system/turbotrader-gpt.service && ! -e /etc/turbotrader-gpt/private.env ]] || { echo "Gateway already exists; refusing to replace credentials"; exit 1; }
python3 -m unittest discover -s gateway -p 'test_*.py' -v
read -r -s -p 'OpenAI API kalitingizni shu yerga kiriting (ekranda ko‘rinmaydi): ' KEY
echo
[[ "$KEY" =~ ^sk-[A-Za-z0-9_-]{16,300}$ ]] || { unset KEY; echo "Invalid key format"; exit 1; }
TOKEN=$(python3 -c 'import secrets;print(secrets.token_urlsafe(32))')
if ! id turbogpt >/dev/null 2>&1; then
  useradd --system --home-dir /var/lib/turbotrader-gpt --shell /usr/sbin/nologin turbogpt
fi
install -d -m 0755 /opt/turbotrader-gpt/gateway
install -m 0644 gateway/advisor.py gateway/__init__.py /opt/turbotrader-gpt/gateway/
install -d -m 0700 /etc/turbotrader-gpt
install -d -m 0700 -o turbogpt -g "$(id -gn turbogpt)" /var/lib/turbotrader-gpt
printf 'OPENAI_API_KEY=%s\nTURBO_GATEWAY_TOKEN=%s\nTURBO_STATE_DIR=/var/lib/turbotrader-gpt\n' "$KEY" "$TOKEN" > /etc/turbotrader-gpt/private.env
unset KEY
chmod 0600 /etc/turbotrader-gpt/private.env
install -m 0644 gateway/turbotrader-gpt.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now turbotrader-gpt.service
for i in {1..15}; do
  if curl --silent --fail --max-time 2 http://127.0.0.1:8765/healthz >/dev/null; then break; fi
  sleep 1
done
curl --silent --fail --max-time 3 http://127.0.0.1:8765/healthz >/dev/null
# Serve (not Funnel) restricts the HTTPS endpoint to the existing private tailnet.
tailscale serve --bg --https=443 http://127.0.0.1:8765
HOST=$(tailscale status --json | python3 -c 'import json,sys;print(json.load(sys.stdin)["Self"]["DNSName"].rstrip("."))')
curl --silent --fail --max-time 20 "https://$HOST/healthz" >/dev/null
printf '\nGateway URL: https://%s/v1/analysis\nGateway Token: %s\n' "$HOST" "$TOKEN"
printf 'Keep this token private. Local and HTTPS health verified; no paid API call made.\n'
unset TOKEN
