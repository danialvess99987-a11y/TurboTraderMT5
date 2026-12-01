# Contabo transport diagnostic deployment (read-only)

This procedure deploys ONLY a WebSocket latency diagnostic. It does not enable trading, accept signals, or modify MT5.

## On Ubuntu 24.04 VPS
Use a dedicated non-root account and a checked-out copy of the audit branch. Verify source code before running. The service unit assumes a system user named `turbotrader`, with read/execute access to `/opt/turbotrader` and its virtual environment. Create that user and grant directory access before enabling the unit; do not run the service as root.

```bash
cd /opt/turbotrader
git fetch origin pro/global-evolution-audit-20261201
git checkout pro/global-evolution-audit-20261201
python3 -m venv .venv
.venv/bin/pip install -r server/requirements.txt
```

Create a root-owned environment file with mode 0600 at `/etc/turbotrader/diagnostics.env`:
```ini
TURBOTRADER_DIAG_TOKEN=REPLACE_WITH_A_LONG_RANDOM_SECRET
```
Generate the token on the VPS; never commit it. Configure the systemd service using `server/deploy/turbotrader-diagnostics.service`. The unit binds only to 127.0.0.1:8765, not the public network.

```bash
sudo install -m 0644 server/deploy/turbotrader-diagnostics.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now turbotrader-diagnostics.service
sudo systemctl status turbotrader-diagnostics.service --no-pager
curl -fsS http://127.0.0.1:8765/health
```

## Public access
Before any phone connection, configure an authenticated TLS reverse proxy with a trusted certificate and a firewall rule that exposes only HTTPS. Do not expose port 8765. The WebSocket path is `/ws/diagnostics` and the client must send an `Authorization: Bearer <token>` header. Verify reverse-proxy WebSocket upgrade forwarding.

From a separate trusted client:
```bash
TURBOTRADER_DIAG_TOKEN='your-token' python -m server.latency_probe wss://YOUR_DOMAIN/ws/diagnostics
```
Record median and p95 RTT and packet failures. RTT includes both directions and is not broker order execution latency. Do not infer one-way delay by dividing RTT by two without evidence of path symmetry.

## Rollback
```bash
sudo systemctl disable --now turbotrader-diagnostics.service
```

Status: instructions and service unit committed only; no Contabo deployment or test run confirmed.
