#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$(readlink -f "$0")")/.."
[[ $(id -u) = 0 && -t 0 && -t 1 ]] || { echo "Run in interactive root SSH"; exit 1; }
[[ -f /etc/turbotrader-gpt/private.env && -f /etc/systemd/system/turbotrader-gpt.service ]]
python3 -m unittest discover -s gateway -p 'test_*.py' -v
python3 - <<'PY'
import os,secrets,tempfile
from pathlib import Path
p=Path("/etc/turbotrader-gpt/private.env")
s=p.read_text().splitlines()
assert sum(x.startswith("TURBO_GATEWAY_TOKEN=") for x in s)==1
assert sum(x.startswith("OPENAI_API_KEY=") for x in s)==1
assert sum(x.startswith("TURBO_HISTORY_WRITE_TOKEN=") for x in s)<=1
if not any(x.startswith("TURBO_HISTORY_WRITE_TOKEN=") for x in s):
    fd,name=tempfile.mkstemp(dir=p.parent)
    try:
        with os.fdopen(fd,"w") as out:
            out.write("\n".join(s+["TURBO_HISTORY_WRITE_TOKEN="+secrets.token_urlsafe(32)])+"\n")
        os.replace(name,p)
    finally:
        if os.path.exists(name):os.unlink(name)
PY
cp -a /opt/turbotrader-gpt/gateway/advisor.py /opt/turbotrader-gpt/gateway/advisor.py.before-history
install -m 0644 gateway/advisor.py /opt/turbotrader-gpt/gateway/advisor.py
systemctl restart turbotrader-gpt.service
if ! (for i in {1..15}; do
   if curl -fsS --max-time 2 http://127.0.0.1:8765/healthz >/dev/null; then exit 0; fi
   sleep 1
done; exit 1); then
  cp -a /opt/turbotrader-gpt/gateway/advisor.py.before-history /opt/turbotrader-gpt/gateway/advisor.py
  systemctl restart turbotrader-gpt.service
  echo "History upgrade failed; prior gateway restored"; exit 1
fi
python3 - <<'PY'
import json,subprocess,urllib.request,urllib.error
from pathlib import Path
s=dict(x.split("=",1) for x in Path("/etc/turbotrader-gpt/private.env").read_text().splitlines() if "=" in x)
host=json.loads(subprocess.check_output(["tailscale","status","--json"]))["Self"]["DNSName"].rstrip(".")
url="https://"+host
req=urllib.request.Request(url+"/v1/history/XAUUSDM",headers={"Authorization":"Bearer "+s["TURBO_GATEWAY_TOKEN"]})
try:
    with urllib.request.urlopen(req,timeout=15) as res: assert res.status==200
except urllib.error.HTTPError as e:
    assert e.code==503,"history route unavailable"
print("HISTORY_GATEWAY_READY — existing phone token preserved; no paid call")
print("Collector Gateway URL: "+url)
print("Collector WRITE token (private): "+s["TURBO_HISTORY_WRITE_TOKEN"])
print("No MT5 history until collector is running; never share the write token.")
PY
