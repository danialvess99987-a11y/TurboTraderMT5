import pandas as pd
import pytest
from broker_basket_replay import Spec
from champion_challenger import Candidate,audit

def sample():
    times=pd.date_range("2026-01-01",periods=1000,freq="s",tz="UTC")
    q=pd.DataFrame({"time":times,"bid":100.,"ask":100.1,"symbol":"XAUUSDm"})
    s=pd.DataFrame({"time":times[::10],"side":"BUY","symbol":"XAUUSDm"})
    spec=Spec(100,.01,3,2,.01,1000,2000,5000,.9,6)
    return q,s,spec

def test_costs_reject_flat_market():
    q,s,spec=sample()
    r=audit(q,{"a":s},[Candidate("old","a",spec),Candidate("new","a",spec)],"old",20)
    assert r["verdict"]=="NO_TRAINING_WINNER"
    assert r["promotion_allowed"] is False
    assert "evaluation" not in r

def test_reject_cross_asset_stream():
    q,s,spec=sample()
    s["symbol"]="BTCUSDm"
    with pytest.raises(ValueError):
        audit(q,{"a":s},[Candidate("old","a",spec),Candidate("new","a",spec)],"old",20)
