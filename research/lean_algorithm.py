from AlgorithmImports import *
from datetime import datetime, timedelta
from collections import deque
import os

class TurboReferenceBar(PythonData):
    def get_source(self, config, date, is_live_mode):
        if is_live_mode:
            raise RuntimeError("TurboTrader research is offline only")
        name = date.strftime("%Y%m%d") + ".csv"
        return SubscriptionDataSource("/TurboInput/" + name, SubscriptionTransportMedium.LOCAL_FILE)

    def reader(self, config, line, date, is_live_mode):
        if is_live_mode or not line or line.startswith("time"):
            return None
        t, o, h, l, c = line.split(",")
        bar = TurboReferenceBar()
        bar.symbol = config.symbol
        bar.time = datetime.strptime(t,"%Y-%m-%d %H:%M:%S")
        bar.end_time = bar.time + timedelta(minutes=5)
        bar.value = float(c)
        bar["Open"] = float(o)
        bar["High"] = float(h)
        bar["Low"] = float(l)
        return bar

class TurboLeanAudit(QCAlgorithm):
    """Independent event-driven one-bar return audit; never sends any orders."""
    def initialize(self):
        if self.live_mode:
            raise RuntimeError("offline only")
        first = datetime.strptime(self.get_parameter("start"), "%Y%m%d")
        last = datetime.strptime(self.get_parameter("end"), "%Y%m%d")
        self.set_start_date(first.year,first.month,first.day)
        self.set_end_date(last.year,last.month,last.day)
        self.set_time_zone(TimeZones.UTC)
        self.set_cash(10000)
        self.ref = self.add_data(TurboReferenceBar,"TURBOREF",Resolution.MINUTE,TimeZones.UTC,False).symbol
        self.closes = deque(maxlen=26)
        self.previous = None
        self.side = 0
        self.n = 0
        self.total = 0.0
        self.cost = float(self.get_parameter("cost-bps"))

    def on_data(self, data):
        if self.ref not in data:
            return
        b = data[self.ref]
        if self.previous is not None and b.time != self.previous + timedelta(minutes=5):
            self.closes.clear()
            self.side = 0
        if self.side:
            self.total += self.side * (float(b.value)/float(b["Open"])-1)*10000 - self.cost
            self.n += 1
        self.closes.append(float(b.value))
        self.previous = b.time
        self.side = 0
        if len(self.closes)==26:
            x = list(self.closes)
            fast = sum(x[-9:])/9
            slow = sum(x)/26
            self.side = 1 if fast>slow else -1 if fast<slow else 0

    def on_end_of_algorithm(self):
        self.log("TURBO_LEAN_AUDIT trades={} net_bps={:.6f}".format(self.n,self.total))
        if self.n==0:
            raise RuntimeError("No audited observations")
