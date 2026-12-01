"""Unit tests for WebSocket RTT measurement without requiring a VPS."""
import asyncio
import json
import pytest
from server.latency_probe import measure


def test_requires_tls():
    with pytest.raises(ValueError, match="wss"):
        asyncio.run(measure("ws://localhost/ws/diagnostics"))


def test_requires_token(monkeypatch):
    monkeypatch.delenv("TURBOTRADER_DIAG_TOKEN", raising=False)
    with pytest.raises(ValueError, match="TOKEN"):
        asyncio.run(measure("wss://example.test/ws/diagnostics"))


def test_rejects_mismatched_sequence(monkeypatch):
    monkeypatch.setenv("TURBOTRADER_DIAG_TOKEN", "unit-test-token")

    class Socket:
        async def send(self, message):
            self.last = json.loads(message)

        async def recv(self):
            return json.dumps({"kind": "pong", "sequence": self.last["sequence"] + 1})

    class Connection:
        async def __aenter__(self):
            return Socket()

        async def __aexit__(self, *args):
            return False

    def fake_connect(*args, **kwargs):
        return Connection()

    monkeypatch.setattr("server.latency_probe.websockets.connect", fake_connect)
    with pytest.raises(RuntimeError, match="Unexpected reply"):
        asyncio.run(measure("wss://example.test/ws/diagnostics", samples=1))
