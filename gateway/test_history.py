import tempfile
import unittest
from pathlib import Path
from gateway import advisor as g
NOW=1800000000000
def sample(symbol="XAUUSDM",last=NOW-300000,n=20):
    return (g.HISTORY_HEADER+"\n"+"\n".join(f"{symbol},{last-(n-1-i)*300000},100,102,99,101" for i in range(n))+"\n").encode()
class HistoryTests(unittest.TestCase):
    def test_fresh_history(self):
        self.assertEqual(g.validate_history(sample(),"XAUUSDM",NOW),NOW-300000)
    def test_reject_invalid(self):
        for raw in [sample("BTCUSDM"),sample(last=NOW),sample(last=NOW-900000),sample(n=19),
                    sample().replace(b",100,102,99,101",b",100,98,99,101"),sample()+b"junk"]:
            with self.assertRaises(ValueError):g.validate_history(raw,"XAUUSDM",NOW)
    def test_atomic_and_no_rollback(self):
        with tempfile.TemporaryDirectory() as d:
            folder=Path(d)
            raw=sample()
            g.save_history(folder,"XAUUSDM",raw,NOW)
            self.assertEqual((folder/"XAUUSDM.csv").read_bytes(),raw)
            with self.assertRaises(ValueError):g.save_history(folder,"XAUUSDM",sample(last=NOW-600000),NOW)
            self.assertEqual((folder/"XAUUSDM.csv").read_bytes(),raw)
