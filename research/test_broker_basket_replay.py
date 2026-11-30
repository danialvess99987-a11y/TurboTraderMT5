import pandas as pd
import pytest
from broker_basket_replay import Spec,replay,summarize

def fixture(prices):
    t=pd.date_range("2026-01-01",periods=len(prices),freq="s",tz="UTC")
    q=pd.DataFrame({"time":t,"bid":prices,"ask":[x+0.1 for x in prices]})
    s=pd.DataFrame({"time":[t[0]],"side":["BUY"]})
    return q,s

def spec(**kwargs):
    vals=dict(usd_per_price_unit_per_lot=100,lot=.01,count=3,
              commission_round_trip_per_lot=2,adverse_slippage_price=0,
              latency_ms=1000,max_quote_gap_ms=2000,max_hold_ms=5000,tp=.9,sl=6)
    return Spec(**(vals|kwargs))

def test_latency_can_turn_tp_into_loss():
    q,s=fixture([100,100,100.5,99.9,99.9,99.9,99.9])
    result=replay(q,s,spec())
    assert result[0]["reason"]=="TP"
    assert result[0]["net_usd"]==pytest.approx(-.66)
    assert summarize(result)["win_rate"]==0
    assert not summarize(result)["promotion_allowed"]

def test_gap_not_fabricated():
    q,s=fixture([100,100,102,102])
    q.loc[2:,"time"]+=pd.Timedelta(seconds=30)
    x=replay(q,s,spec())
    assert x[0]["status"]=="UNRESOLVED"
    assert summarize(x)["unresolved"]==1

def test_reject_invalid_quote():
    q,s=fixture([100,100,100])
    q.loc[1,"ask"]=99
    with pytest.raises(ValueError):replay(q,s,spec())

def test_sell_executes_on_opposite_quote():
    q,s=fixture([100,100,99,99,99])
    s["side"]="SELL"
    r=replay(q,s,spec())
    assert r[0]["reason"]=="TP"
    assert r[0]["net_usd"]==pytest.approx(2.64)
