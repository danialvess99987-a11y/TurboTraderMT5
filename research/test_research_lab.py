import numpy as np
import pandas as pd
import pytest
from research_lab import features,split,smoke_data,metrics,run

def test_no_future_features():
    d=smoke_data()
    a=features(d.iloc[:900]);b=features(d)
    pd.testing.assert_frame_equal(a,b.iloc[:len(a)].reset_index(drop=True))

def test_gap_and_split():
    d=smoke_data()
    d.loc[600:,"time"]+=pd.Timedelta(minutes=5)
    f=features(d)
    assert not (f.exit_time-f.time!=pd.Timedelta(minutes=10)).any()
    a,b,c=split(f)
    assert a.exit_time.max()<b.time.min()
    assert b.exit_time.max()<c.time.min()

def test_bad_input():
    d=smoke_data()
    with pytest.raises(ValueError):features(d.iloc[::-1])
    d.loc[100,"high"]=0
    with pytest.raises(ValueError):features(d)

def test_costs():
    d=pd.DataFrame({"target":[20.,-10.,15.]})
    a=metrics(d,np.ones(3),5.)
    assert a["mean_bps"]==pytest.approx(10/3)
    assert a["drawdown_bps"]==15

def test_real_libraries_offline(tmp_path):
    r=run(smoke_data(),tmp_path,"EURUSD",2.,2,True)
    assert r["promotion_allowed"] is False
    assert r["onnx_parity_max_abs_error"]<.01
    assert (tmp_path/"candidate.onnx").exists()
