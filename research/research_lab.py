"""Offline research only. No orders, secrets, MT5 access or automatic model promotion."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
import pandas as pd
import optuna
from xgboost import XGBRegressor
import onnxmltools
from onnxmltools.convert.common.data_types import FloatTensorType
import onnxruntime as ort
import vectorbt as vbt

FEATURES = ["r1", "r3", "r12", "ema_gap", "vol12", "range", "position"]
ASSETS = {"BTCUSD", "ETHBTC", "XAUUSD", "USOIL", "XAGUSD", "EURUSD", "USDJPY", "GBPUSD"}

def features(raw):
    """Timestamp is opening time UTC. Features at bar close; target next open-to-close."""
    d = raw[["time", "open", "high", "low", "close"]].copy()
    d["time"] = pd.to_datetime(d["time"], utc=True, errors="raise")
    if d.time.isna().any() or not d.time.is_monotonic_increasing or d.time.duplicated().any():
        raise ValueError("unordered/duplicate/invalid times")
    for k in ["open", "high", "low", "close"]:
        d[k] = pd.to_numeric(d[k], errors="raise")
    p = d[["open", "high", "low", "close"]].to_numpy()
    if not np.isfinite(p).all() or (p <= 0).any() or (d.high < d[["open","close"]].max(axis=1)).any() or (d.low > d[["open","close"]].min(axis=1)).any():
        raise ValueError("invalid OHLC")
    parts = []
    for _, s in d.groupby(d.time.diff().ne(pd.Timedelta(minutes=5)).cumsum()):
        s = s.copy()
        z = s.close
        for n in (1,3,12):
            s[f"r{n}"] = z.pct_change(n) * 1e4
        s["ema_gap"] = (z.ewm(span=9,adjust=False).mean()-z.ewm(span=26,adjust=False).mean())/z*1e4
        s["vol12"] = s.r1.rolling(12).std()
        s["range"] = (s.high-s.low)/z*1e4
        s["position"] = (z-s.low)/(s.high-s.low).replace(0,np.nan)
        s["next_open"] = s.open.shift(-1)
        s["next_close"] = z.shift(-1)
        s["exit_time"] = s.time.shift(-1) + pd.Timedelta(minutes=5)
        s["target"] = (s.next_close/s.next_open-1)*1e4
        parts.append(s.iloc[60:].dropna(subset=FEATURES+["target"]))
    if not parts:
        raise ValueError("no history")
    return pd.concat(parts,ignore_index=True)

def split(d):
    if len(d)<600:
        raise ValueError("at least 600 usable samples required")
    a,b = len(d)//2, len(d)*3//4
    # Purge labels whose exits reach the next block's first decision.
    tr=d.iloc[:a]; va=d.iloc[a:b]; te=d.iloc[b:]
    return tr[tr.exit_time<va.time.iloc[0]],va[va.exit_time<te.time.iloc[0]],te

def decisions(pred, threshold):
    return np.where(pred>threshold,1,np.where(pred < -threshold,-1,0))

def metrics(d, sides, cost):
    chosen=sides!=0
    vals=(sides*d.target.to_numpy()-cost)[chosen]
    if not len(vals):
        return {"trades":0,"mean_bps":None,"profit_factor":None,"drawdown_bps":None}
    equity=np.r_[0.,np.cumsum(vals)]
    loss=-vals[vals<0].sum()
    return {"trades":int(len(vals)),"mean_bps":float(vals.mean()),
            "profit_factor":float(vals[vals>0].sum()/loss) if loss>0 else None,
            "drawdown_bps":float(np.max(np.maximum.accumulate(equity)-equity))}

def vector_audit(d,sides,cost):
    """Independent fixed one-unit order simulation, not broker-dollar baskets."""
    p=np.column_stack([d.next_open.to_numpy(),d.next_close.to_numpy()]).ravel()
    orders=np.column_stack([sides,-sides]).ravel()
    pf=vbt.Portfolio.from_orders(pd.Series(p),size=orders,price=p,fees=cost/20000,
                                 direction="both",init_cash=float(max(p)*1000))
    return {"orders":int(pf.orders.count()),"total_return":float(pf.total_return())}

def run(raw, output, asset, cost, trials, synthetic=False):
    if asset not in ASSETS or not np.isfinite(cost) or cost<0 or not 1<=trials<=100:
        raise ValueError("invalid research configuration")
    if len(raw)>1_000_000:
        raise ValueError("input too large")
    d=features(raw)
    tr,va,te=split(d)
    def x(s): return s[FEATURES].to_numpy(dtype=np.float32)
    def model(params):
        return XGBRegressor(**params,n_jobs=1,random_state=42,objective="reg:squarederror",tree_method="hist")
    def objective(trial):
        p={"n_estimators":trial.suggest_int("n_estimators",30,120),
           "max_depth":trial.suggest_int("max_depth",2,4),
           "learning_rate":trial.suggest_float("learning_rate",.02,.15,log=True)}
        threshold=trial.suggest_float("threshold",max(cost,0.1),max(cost*4,10.0))
        m=model(p);m.fit(x(tr),tr.target)
        s=decisions(m.predict(x(va)),threshold)
        a=metrics(va,s,cost)
        if a["trades"]<30: return -1e6
        return a["mean_bps"]-a["drawdown_bps"]/a["trades"]
    study=optuna.create_study(direction="maximize",sampler=optuna.samplers.TPESampler(seed=42))
    study.optimize(objective,n_trials=trials)
    p=dict(study.best_params); threshold=p.pop("threshold")
    # Freeze before holdout; no retraining/tuning on holdout.
    m=model(p);m.fit(x(tr),tr.target)
    pred=m.predict(x(te))
    side=decisions(pred,threshold)
    report={"asset":asset,"synthetic":synthetic,"features":FEATURES,"trials":trials,
        "cost_assumption_bps":cost,"threshold":threshold,"train_rows":len(tr),
        "validation_rows":len(va),"holdout_rows":len(te),
        "holdout":metrics(te,side,cost),"stress":metrics(te,side,2*cost),
        "vectorbt_audit":vector_audit(te,side,cost),"promotion_allowed":False}
    proto=onnxmltools.convert_xgboost(m,initial_types=[("input",FloatTensorType([None,len(FEATURES)]))],target_opset=15)
    data=proto.SerializeToString()
    sess=ort.InferenceSession(data,providers=["CPUExecutionProvider"])
    converted=sess.run(None,{"input":x(te)})[0].reshape(-1)
    np.testing.assert_allclose(pred,converted,rtol=1e-4,atol=1e-3)
    report["onnx_parity_max_abs_error"]=float(np.max(np.abs(pred-converted)))
    report["onnx_sha256"]=hashlib.sha256(data).hexdigest()
    output=Path(output);output.mkdir(parents=True,exist_ok=True)
    # Candidate model stays offline; no Android asset copy, no publishing, no live orders.
    (output/"candidate.onnx").write_bytes(data)
    (output/"report.json").write_text(json.dumps(report,indent=2,allow_nan=False))
    return report

def smoke_data(n=1200):
    rng=np.random.default_rng(42)
    o=100*np.exp(np.cumsum(rng.normal(0,.001,n)))
    c=o*np.exp(rng.normal(.0003,.001,n))
    return pd.DataFrame({"time":pd.date_range("2020-01-01",periods=n,freq="5min",tz="UTC"),
        "open":o,"close":c,"high":np.maximum(o,c)*1.0002,"low":np.minimum(o,c)*.9998})

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--csv",type=Path)
    parser.add_argument("--synthetic",action="store_true")
    parser.add_argument("--asset",required=True)
    parser.add_argument("--cost-bps",type=float,required=True)
    parser.add_argument("--trials",type=int,default=12)
    parser.add_argument("--out",type=Path,required=True)
    a=parser.parse_args()
    if a.synthetic==(a.csv is not None): parser.error("choose exactly one of --csv / --synthetic")
    raw=smoke_data() if a.synthetic else pd.read_csv(a.csv)
    print(json.dumps(run(raw,a.out,a.asset,a.cost_bps,a.trials,a.synthetic),indent=2))
