"""Offline champion/challenger audit. Predeclare candidates before opening holdout.
No automatic model promotion. Input quotes/signals are one exact broker symbol.
"""
from dataclasses import dataclass, replace
import math
import pandas as pd
from broker_basket_replay import Spec,replay,summarize

@dataclass(frozen=True)
class Candidate:
    name: str
    signal_key: str
    spec: Spec

def audit(quotes, streams, candidates, champion_name, min_trades=30):
    if not 2<=len(candidates)<=24 or len({c.name for c in candidates})!=len(candidates):
        raise ValueError("2-24 distinct predeclared candidates required")
    if min_trades<20:raise ValueError("minimum 20 trades per block")
    q=quotes.copy()
    q["time"]=pd.to_datetime(q.time,utc=True,errors="raise")
    if q.time.isna().any() or not q.time.is_monotonic_increasing or q.time.duplicated().any():
        raise ValueError("invalid chronological quote stream")
    if len(q)<200:raise ValueError("insufficient quote history")
    if "symbol" not in q or q.symbol.nunique(dropna=False)!=1 or q.symbol.isna().any():
        raise ValueError("one exact broker symbol required")
    symbol=q.symbol.iloc[0]
    base=candidates[0].spec
    for c in candidates:
        c.spec.validate()
        if (c.spec.lot,c.spec.count,c.spec.usd_per_price_unit_per_lot,c.spec.max_quote_gap_ms,c.spec.commission_round_trip_per_lot,c.spec.adverse_slippage_price,c.spec.latency_ms)!=(base.lot,base.count,base.usd_per_price_unit_per_lot,base.max_quote_gap_ms,base.commission_round_trip_per_lot,base.adverse_slippage_price,base.latency_ms):
            raise ValueError("fixed exposure and base execution assumptions across candidates")
        if c.signal_key not in streams:raise ValueError("missing predeclared signal stream")
    champ=next((c for c in candidates if c.name==champion_name),None)
    if champ is None:raise ValueError("missing champion")
    horizon=max(c.spec.max_hold_ms+4*c.spec.latency_ms+4*c.spec.max_quote_gap_ms for c in candidates)
    bounds=[q.time.iloc[0],q.time.iloc[len(q)//2],q.time.iloc[3*len(q)//4],q.time.iloc[-1]+pd.Timedelta(milliseconds=1)]
    blocks=list(zip(bounds[:-1],bounds[1:]))
    prepared={}
    for key,v in streams.items():
        s=v.copy()
        s["time"]=pd.to_datetime(s.time,utc=True,errors="raise")
        if s.time.isna().any() or not s.time.is_monotonic_increasing or s.time.duplicated().any():
            raise ValueError("invalid signal timestamps")
        if "symbol" not in s or (s.symbol!=symbol).any():raise ValueError("signal symbol mismatch")
        prepared[key]=s
    def run(c,index,stress):
        start,end=blocks[index]
        data=q[(q.time>=start)&(q.time<end)]
        cutoff=end-pd.Timedelta(milliseconds=horizon)
        ss=prepared[c.signal_key]
        ss=ss[(ss.time>=start)&(ss.time<cutoff)]
        spec=c.spec
        if stress:
            spec=replace(spec,latency_ms=spec.latency_ms*2,
                adverse_slippage_price=spec.adverse_slippage_price*2,
                commission_round_trip_per_lot=spec.commission_round_trip_per_lot*1.5)
        report=summarize(replay(data,ss,spec))
        days=max((end-start).total_seconds()/86400,1e-9)
        report["net_per_calendar_day"]=report["net_usd"]/days
        return report
    def passed(x):
        return (x["closed"]>=min_trades and x["unresolved"]==0 and x["no_entry"]==0
                and x["net_usd"]>0 and x["profit_factor"] is not None
                and x["profit_factor"]>=1.3 and x["drawdown_usd"]<=x["net_usd"])
    training=[]
    for c in candidates:
        normal,stress=run(c,0,False),run(c,0,True)
        training.append((c,normal,stress))
    eligible=[x for x in training if passed(x[1]) and passed(x[2])]
    report={"symbol":symbol,"training":{c.name:{"base":a,"stress":b} for c,a,b in training},
            "selected":None,"promotion_allowed":False,"verdict":"NO_TRAINING_WINNER"}
    if not eligible:return report
    # Freeze one candidate based solely on training. No second-best retries.
    chosen=max(eligible,key=lambda x:(x[2]["net_per_calendar_day"],-x[2]["drawdown_usd"]))[0]
    report["selected"]=chosen.name
    report["evaluation"]={}
    accepted=True
    for index,name in ((1,"validation"),(2,"holdout")):
        trial=[run(chosen,index,k) for k in (False,True)]
        control=[run(champ,index,k) for k in (False,True)]
        report["evaluation"][name]={"challenger":trial,"champion":control}
        accepted &= all(passed(x) for x in trial) and all(
            a["net_per_calendar_day"]>=b["net_per_calendar_day"] and
            a["drawdown_usd"]<=b["drawdown_usd"] and b["unresolved"]==0 and b["no_entry"]==0
            for a,b in zip(trial,control))
    report["verdict"]="DEMO_REVIEW_ONLY" if accepted else "REJECT"
    return report
