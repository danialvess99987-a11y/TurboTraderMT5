"""Offline broker-quote basket replay. No order execution, no model promotion.

Inputs must be actual broker bid/ask snapshots with UTC timestamps and a
precommitted signal stream. Only linear USD-account instruments with a verified
USD P&L conversion factor per price unit are supported. Never infer contract
specs from symbol names; reject variable currency conversion use cases.
"""
from dataclasses import dataclass
import math
import numpy as np
import pandas as pd

@dataclass(frozen=True)
class Spec:
    usd_per_price_unit_per_lot: float
    lot: float
    count: int
    commission_round_trip_per_lot: float
    adverse_slippage_price: float
    latency_ms: int
    max_quote_gap_ms: int
    max_hold_ms: int
    tp: float
    sl: float
    def validate(self):
        positive=(self.usd_per_price_unit_per_lot,self.lot,self.tp,self.sl)
        nonnegative=(self.commission_round_trip_per_lot,self.adverse_slippage_price)
        if not all(math.isfinite(x) and x>0 for x in positive):
            raise ValueError("invalid size, contract or exits")
        if not all(math.isfinite(x) and x>=0 for x in nonnegative):
            raise ValueError("invalid cost")
        if type(self.count) is not int or self.count<1:
            raise ValueError("invalid position count")
        if any(type(x) is not int for x in (self.latency_ms,self.max_quote_gap_ms,self.max_hold_ms)):
            raise ValueError("integer millisecond durations required")
        if self.latency_ms<0 or self.max_quote_gap_ms<=0 or self.max_hold_ms<=0:
            raise ValueError("invalid durations")

def _times(series):
    t=pd.to_datetime(series,utc=True,errors="raise")
    if t.isna().any() or not t.is_monotonic_increasing or t.duplicated().any():
        raise ValueError("unique ordered timestamps required")
    return t.astype("int64").to_numpy()//1_000_000

def replay(quotes, signals, spec):
    """Entry and exit at first observed executable quote after modeled delay.
    Open baskets cannot overlap. Missing quotes create unresolved trades, never
    fabricated fills. Assumes simultaneous basket fills; not an execution guarantee.
    """
    spec.validate()
    times=_times(quotes["time"])
    st=_times(signals["time"])
    bid=quotes["bid"].to_numpy(dtype=float);ask=quotes["ask"].to_numpy(dtype=float)
    if len(times)<2 or not np.isfinite(bid).all() or not np.isfinite(ask).all() or (bid<=0).any() or (ask<bid).any():
        raise ValueError("invalid bid/ask")
    if len(np.unique(times))!=len(times) or len(np.unique(st))!=len(st):
        raise ValueError("duplicate millisecond timestamps")
    sides=signals["side"].tolist()
    if any(x not in ("BUY","SELL") for x in sides):raise ValueError("invalid side")
    k=spec.usd_per_price_unit_per_lot*spec.lot*spec.count
    commission=spec.commission_round_trip_per_lot*spec.lot*spec.count
    out=[];busy_until=-1
    for t,side in zip(st,sides):
        if t<=busy_until:continue
        i=int(np.searchsorted(times,t+spec.latency_ms,side="left"))
        if i>=len(times) or times[i]-(t+spec.latency_ms)>spec.max_quote_gap_ms:
            out.append({"signal_ms":int(t),"status":"NO_ENTRY_QUOTE"})
            continue
        entry=ask[i]+spec.adverse_slippage_price if side=="BUY" else bid[i]-spec.adverse_slippage_price
        if entry<=0:raise ValueError("invalid simulated entry")
        def pnl(j, slip):
            exit_price=bid[j]-slip if side=="BUY" else ask[j]+slip
            return (exit_price-entry)*(1 if side=="BUY" else -1)*k-commission
        record={"signal_ms":int(t),"entry_ms":int(times[i]),"side":side,"status":"UNRESOLVED"}
        busy_until=int(times[-1])
        for j in range(i,len(times)):
            if j>i and times[j]-times[j-1]>spec.max_quote_gap_ms:
                record["reason"]="QUOTE_GAP";break
            marked=pnl(j,0)
            reason="SL" if marked<=-spec.sl else "TP" if marked>=spec.tp else "TIME" if times[j]-times[i]>=spec.max_hold_ms else None
            if reason is None:continue
            x=int(np.searchsorted(times,times[j]+spec.latency_ms,side="left"))
            if x>=len(times) or times[x]-(times[j]+spec.latency_ms)>spec.max_quote_gap_ms or (np.diff(times[j:x+1])>spec.max_quote_gap_ms).any():
                record["reason"]="EXIT_QUOTE_GAP";break
            record.update(status="CLOSED",reason=reason,exit_ms=int(times[x]),
                          net_usd=float(pnl(x,spec.adverse_slippage_price)))
            busy_until=int(times[x]);break
        out.append(record)
    return out

def summarize(rows):
    closed=[x["net_usd"] for x in rows if x["status"]=="CLOSED"]
    unresolved=sum(x["status"]=="UNRESOLVED" for x in rows)
    n=len(closed);wins=sum(x>0 for x in closed)
    gains=sum(x for x in closed if x>0);loss=-sum(x for x in closed if x<0)
    eq=np.r_[0.,np.cumsum(closed)]
    return {"closed":n,"unresolved":unresolved,"no_entry":sum(x["status"]=="NO_ENTRY_QUOTE" for x in rows),
            "win_rate":wins/n if n else None,"net_usd":sum(closed),
            "expectancy_usd":sum(closed)/n if n else None,"profit_factor":gains/loss if loss else None,
            "drawdown_usd":float(np.max(np.maximum.accumulate(eq)-eq)),
            "promotion_allowed":False}
