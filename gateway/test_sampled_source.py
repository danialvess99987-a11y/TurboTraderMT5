import unittest
from gateway import advisor as g
from gateway.test_advisor import payload,NOW
class SampledSourceTest(unittest.TestCase):
    def test_source(self):
        self.assertEqual(g.validate(payload(source="mt5_screen_sampled"),NOW)["source"],"mt5_screen_sampled")

    def test_visual_advisory_source(self):
        self.assertEqual(g.validate(payload(source="mt5_screen_visual"),NOW)["source"],"mt5_screen_visual")
