"""Measure WebSocket round-trip time against the read-only Contabo diagnostics endpoint.

Usage:
  pip install websockets
  TURBOTRADER_DIAG_TOKEN=... python -m server.latency_probe wss://host/ws/diagnostics

The endpoint must be served over TLS when used across the internet.
"""
import asyncio
import json
import os
import statistics
import sys
import time

import websockets


async def measure(url: str, samples: int = 30, interval_ms: int = 200) -> dict:
    if not url.startswith("wss://"):
        raise ValueError("Public diagnostics require wss://")
    token = os.environ.get("TURBOTRADER_DIAG_TOKEN", "")
    if not token:
        raise ValueError("Set TURBOTRADER_DIAG_TOKEN")
    latencies = []
    async with websockets.connect(url, additional_headers={"Authorization": f"Bearer {token}"}, open_timeout=10, max_size=4096) as socket:
        for sequence in range(samples):
            start = time.perf_counter_ns()
            await socket.send(json.dumps({"kind": "ping", "sequence": sequence}))
            reply = json.loads(await asyncio.wait_for(socket.recv(), timeout=5))
            elapsed_ms = (time.perf_counter_ns() - start) / 1_000_000
            if reply.get("kind") != "pong" or reply.get("sequence") != sequence:
                raise RuntimeError(f"Unexpected reply for sequence {sequence}")
            latencies.append(elapsed_ms)
            if sequence < samples - 1:
                await asyncio.sleep(interval_ms / 1000)
    ordered = sorted(latencies)
    return {
        "samples": samples,
        "min_ms": round(ordered[0], 2),
        "median_ms": round(statistics.median(ordered), 2),
        "p95_ms": round(ordered[max(0, (95 * samples + 99) // 100 - 1)], 2),
        "max_ms": round(ordered[-1], 2),
    }


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python -m server.latency_probe wss://host/ws/diagnostics")
    print(json.dumps(asyncio.run(measure(sys.argv[1])), indent=2))
