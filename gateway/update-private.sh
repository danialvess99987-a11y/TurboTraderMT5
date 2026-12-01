#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$(readlink -f "$0")")/.."
[[ $(id -u) = 0 && -t 0 && -t 1 ]] || { echo "Run interactively as root"; exit 1; }
[[ -f /etc/turbotrader-gpt/private.env && -f /etc/systemd/system/turbotrader-gpt.service ]]
python3 -m unittest discover -s gateway -p 'test_*.py' -v
python3 - <<'PY'
import os,secrets,tempfile
from pathlib import Path
p=Path("/etc/turbotrader-gpt/private.env")
s=p.read_text().splitlines()
assert sum(x.startswith("TURBO_GATEWAY_TOKEN=") for x in s)==1
assert sum(x.startswith("OPENAI_API_KEY=") for x in s)==1
fd,name=tempfile.mkstemp(dir=p.parent)
try:
    with os.fdopen(fd,"w") as out:
        out.write("\n".join("TURBO_GATEWAY_TOKEN="+secrets.token_urlsafe(32) if x.startswith("TURBO_GATEWAY_TOKEN=") else x for x in s)+"\n")
    os.replace(name,p)
finally:
    if os.path.exists(name):os.unlink(name)
PY
install -m 0644 gateway/advisor.py /opt/turbotrader-gpt/gateway/advisor.py
systemctl restart turbotrader-gpt.service
for i in {1..10}; do
  if curl -fsS --max-time 2 http://127.0.0.1:8765/healthz >/dev/null; then break; fi
  sleep 1
done
python3 - <<'PY'
import json,subprocess,urllib.request
from pathlib import Path
token=next(x.split("=",1)[1] for x in Path("/etc/turbotrader-gpt/private.env").read_text().splitlines() if x.startswith("TURBO_GATEWAY_TOKEN="))
host=json.loads(subprocess.check_output(["tailscale","status","--json"]))["Self"]["DNSName"].rstrip(".")
url="https://"+host
r=urllib.request.Request(url+"/v1/status",headers={"Authorization":"Bearer "+token})
with urllib.request.urlopen(r,timeout=15) as response:
    status=json.load(response)
assert status["status"]=="ready" and status["model"]=="gpt-5.4-mini"
print("GPT_GATEWAY_STATUS_OK — no paid call")
print("Gateway URL: "+url+"/v1/analysis")
print("New Gateway Token: "+token)
print("Do not share token or key.")
PY
