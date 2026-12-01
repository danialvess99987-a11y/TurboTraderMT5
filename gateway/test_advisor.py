import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from gateway import advisor as g

NOW=1800000000000
def payload(**kw):
    data={"version":1,"source":"public_reference_not_broker","symbol":"XAUUSD","observed_at_ms":NOW,
          "score":80,"atr_pct":0.3,"rsi":55,"adx":20,"trend":1}
    data.update(kw)
    return json.dumps(data).encode()
def reply(value,status="completed"):
    return json.dumps({"status":status,"output":[{"type":"message","content":[{"type":"output_text","text":json.dumps(value)}]}],"usage":{"input_tokens":100,"output_tokens":30}}).encode()

class GatewayTests(unittest.TestCase):
    def test_strict_snapshot(self):
        self.assertEqual(g.validate(payload(),NOW)["symbol"],"XAUUSD")
        for raw in (payload(score=True),payload(trend=False),payload(symbol="unknown"),payload(rsi=float("nan")),payload(observed_at_ms=NOW-360001),payload(secret="x"),payload(source="broker")):
            with self.assertRaises(ValueError): g.validate(raw,NOW)
    def test_duplicate_fields(self):
        with self.assertRaises(ValueError):g.decode(b'{"x":1,"x":2}')
    def test_model_request_is_bounded(self):
        p=g.build_request(g.validate(payload(),NOW))
        self.assertEqual(p["model"],"gpt-5.4-mini")
        self.assertFalse(p["store"])
        self.assertEqual(p["max_output_tokens"],256)
        self.assertTrue(p["text"]["format"]["strict"])
        self.assertNotIn("tools",p)
    def test_response(self):
        result,usage=g.parse_response(reply({"assessment":"CAUTION","reason":"Data limited"}))
        self.assertEqual(result["assessment"],"CAUTION")
        self.assertEqual(usage["output_tokens"],30)
        for v in ({"assessment":"BUY","reason":"x"},{"assessment":"REVIEW","reason":""},{"assessment":"REVIEW","reason":"x","order":1}):
            with self.assertRaises(ValueError):g.parse_response(reply(v))
        with self.assertRaises(ValueError):g.parse_response(reply({"assessment":"REVIEW","reason":"x"},"incomplete"))
    def test_persistent_limits_and_clock_rollback(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/"budget.sqlite3"
            with patch.object(g,"DAILY_CALLS",2),patch.object(g,"LIFETIME_CALLS",3):
                b=g.Budget(p)
                self.assertTrue(b.reserve(86400))
                self.assertFalse(g.Budget(p).reserve(86405))
                self.assertTrue(b.reserve(86406))
                self.assertFalse(b.reserve(86520))
                self.assertTrue(b.reserve(172800))
                self.assertFalse(g.Budget(p).reserve(259200))
    def test_usage_status(self):
        with tempfile.TemporaryDirectory() as d:
            b=g.Budget(Path(d)/"budget.sqlite3")
            self.assertTrue(b.reserve(86400))
            b.record(86400,{"input_tokens":100,"output_tokens":30})
            self.assertEqual(b.status(86400),{"daily_calls":1,"daily_limit":g.DAILY_CALLS,"input_tokens":100,"output_tokens":30})
            self.assertEqual(b.status(172800)["daily_calls"],0)
    def test_redirect_denied(self):
        self.assertIsNone(g.NoRedirect().redirect_request(None,None,302,"",{}, "https://example.org"))
