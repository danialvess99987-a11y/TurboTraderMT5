"""Read-only low-latency Android/Contabo diagnostic service.

No broker credentials, trading orders or signal execution are accepted.
Run: uvicorn server.app:app --host 127.0.0.1 --port 8765
Put a TLS reverse proxy and authentication in front before remote exposure.
"""
import os
import time
import hmac
from fastapi import FastAPI, WebSocket, WebSocketDisconnect

app = FastAPI(title="TurboTrader transport diagnostic", version="0.1.0")

@app.get("/health")
def health():
    return {"status": "ok", "server_time_ms": time.time_ns() // 1_000_000}

@app.websocket("/ws/diagnostics")
async def diagnostics(ws: WebSocket):
    expected = os.environ.get("TURBOTRADER_DIAG_TOKEN", "")
    supplied = ws.headers.get("authorization", "")
    if not expected or not hmac.compare_digest(supplied, "Bearer " + expected):
        await ws.close(code=1008, reason="unauthorized")
        return
    await ws.accept()
    try:
        while True:
            msg = await ws.receive_json()
            if not isinstance(msg, dict) or msg.get("kind") != "ping":
                await ws.send_json({"kind": "error", "code": "ping_only"})
                continue
            sequence = msg.get("sequence")
            if not isinstance(sequence, int) or isinstance(sequence, bool) or sequence < 0:
                await ws.send_json({"kind": "error", "code": "bad_sequence"})
                continue
            await ws.send_json({
                "kind": "pong",
                "sequence": sequence,
                "server_received_ms": time.time_ns() // 1_000_000,
            })
    except WebSocketDisconnect:
        pass
