"""Transport checks; intentionally no trading functionality."""
import os
from fastapi.testclient import TestClient
from server.app import app

def test_health():
    with TestClient(app) as client:
        r = client.get("/health")
        assert r.status_code == 200
        assert r.json()["status"] == "ok"
        assert isinstance(r.json()["server_time_ms"], int)

def test_unauthorized_ws():
    os.environ["TURBOTRADER_DIAG_TOKEN"] = "test-token"
    with TestClient(app) as client:
        try:
            with client.websocket_connect("/ws/diagnostics") as ws:
                ws.receive_json()
            assert False, "unauthorized connection accepted"
        except Exception as exc:
            assert getattr(exc, "code", None) == 1008

def test_ping_and_invalid_message():
    os.environ["TURBOTRADER_DIAG_TOKEN"] = "test-token"
    with TestClient(app) as client:
        with client.websocket_connect("/ws/diagnostics", headers={"authorization": "Bearer test-token"}) as ws:
            ws.send_json({"kind": "ping", "sequence": 7})
            result = ws.receive_json()
            assert result["kind"] == "pong"
            assert result["sequence"] == 7
            assert isinstance(result["server_received_ms"], int)
            ws.send_json({"kind": "trade", "sequence": 8})
            assert ws.receive_json()["code"] == "ping_only"
