import numpy as np
import pandas as pd
import pytest
from research_lab import smoke_data
from institutional_metrics import genetic_search,aligned_returns,exposure_risk,venue_depth

def test_genetic_reproducible_and_not_promoted():
    raw=smoke_data()
    a=genetic_search(raw,2.,8,2)
    b=genetic_search(raw,2.,8,2)
    assert a==b
    assert a["variants"]>=8
    assert a["promotion_allowed"] is False

def test_correlation_excludes_future_and_no_fill():
    a=smoke_data(100)
    b=a.copy()
    b.loc[50:,"time"]+=pd.Timedelta(minutes=5)
    cutoff=a.time.iloc[80]
    c,n=aligned_returns({"EURUSD":a,"GBPUSD":b},cutoff,10,288)
    assert n.loc["EURUSD","EURUSD"]==79
    assert n.loc["EURUSD","GBPUSD"]<79
    a.loc[90:,"close"]*=3
    cc,nn=aligned_returns({"EURUSD":a,"GBPUSD":b},cutoff,10,288)
    pd.testing.assert_frame_equal(c,cc)
    pd.testing.assert_frame_equal(n,nn)

def test_risk_rejects_unknown():
    c=pd.DataFrame([[1.,1.],[1.,1.]],index=["a","b"],columns=["a","b"])
    assert exposure_risk(c,{"a":1.,"b":-1.})==0.
    c.loc["a","b"]=np.nan
    with pytest.raises(ValueError):exposure_risk(c,{"a":1.,"b":-1.})

def test_depth_and_crossed_book():
    d=venue_depth([[99.,2.],[98.,1.]],[[101.,1.],[102.,1.]])
    assert d["spread_bps"]==200.
    assert d["notional_imbalance"]>0
    with pytest.raises(ValueError):venue_depth([[101.,1.]],[[100.,1.]])
