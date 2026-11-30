"""Offline multi-asset research primitives. No live orders or model promotion."""
from dataclasses import dataclass
import numpy as np
import pandas as pd
from research_lab import FEATURES, ASSETS, features, split, metrics

@dataclass(frozen=True)
class Genome:
    feature: str
    threshold: float
    polarity: int
    regime: int

def signals(d, g):
    x=d[g.feature].to_numpy()
    s=np.where(x>g.threshold,1,np.where(x < -g.threshold,-1,0))*g.polarity
    if g.regime==1:
        s=np.where(s*np.sign(d.ema_gap.to_numpy())>0,s,0)
    elif g.regime==-1:
        s=np.where(s*np.sign(d.ema_gap.to_numpy())<0,s,0)
    return s

def fitness(d,g,cost):
    a=metrics(d,signals(d,g),cost)
    if a["trades"]<30:
        return -1e9
    return a["mean_bps"]-a["drawdown_bps"]/a["trades"]

def genetic_search(raw,cost,population=32,generations=12,seed=42):
    """Evolution on training block only; freeze one genome before validation/test."""
    if not 8<=population<=128 or not 1<=generations<=100 or not np.isfinite(cost) or cost<0:
        raise ValueError("invalid genetic configuration")
    d=features(raw)
    tr,va,te=split(d)
    rng=np.random.default_rng(seed)
    fields=("r1","r3","r12","ema_gap")
    bounds={k:max(float(np.quantile(np.abs(tr[k]),.9)),.01) for k in fields}
    def new():
        f=str(rng.choice(fields))
        return Genome(f,float(rng.uniform(.01,bounds[f]+.01)),int(rng.choice([-1,1])),int(rng.choice([-1,0,1])))
    def mutate(g):
        if rng.random()<.25:return new()
        return Genome(g.feature,float(np.clip(g.threshold*rng.uniform(.5,1.5),.01,bounds[g.feature]+.01)),
                      g.polarity if rng.random()<.85 else -g.polarity,
                      g.regime if rng.random()<.85 else int(rng.choice([-1,0,1])))
    pool=[new() for _ in range(population)]
    evaluated={}
    for _ in range(generations):
        for g in pool:
            if g not in evaluated:evaluated[g]=fitness(tr,g,cost)
        elites=sorted(pool,key=lambda g:evaluated[g],reverse=True)[:max(2,population//4)]
        pool=elites+[mutate(elites[int(rng.integers(len(elites)))]) for _ in range(population-len(elites))]
    best=max(evaluated,key=evaluated.get)
    return {"genome":best.__dict__,"variants":len(evaluated),
            "train":metrics(tr,signals(tr,best),cost),
            "validation":metrics(va,signals(va,best),cost),
            "holdout":metrics(te,signals(te,best),cost),
            "stress":metrics(te,signals(te,best),2*cost),
            "promotion_allowed":False}

def aligned_returns(bars,as_of,min_pairs=30,window=288):
    """Completed five-minute returns, no forward-fill, no overnight gap return."""
    if not 2<=len(bars)<=8 or set(bars)-ASSETS or min_pairs<3 or window<min_pairs:
        raise ValueError("invalid asset universe/window")
    cutoff=pd.Timestamp(as_of)
    if cutoff.tzinfo is None:raise ValueError("timezone required")
    output={}
    for name,raw in bars.items():
        t=pd.to_datetime(raw.time,utc=True,errors="raise")
        p=pd.to_numeric(raw.close,errors="raise")
        if t.isna().any() or t.duplicated().any() or not t.is_monotonic_increasing or not np.isfinite(p).all() or (p<=0).any():
            raise ValueError("invalid price series")
        valid=(t+pd.Timedelta(minutes=5)<=cutoff)&(t.diff()==pd.Timedelta(minutes=5))
        z=p.pct_change().where(valid)
        output[name]=pd.Series(z.to_numpy(),index=t).dropna()
    aligned=pd.concat(output,axis=1).sort_index().tail(window)
    return aligned.corr(min_periods=min_pairs),aligned.notna().astype(int).T.dot(aligned.notna().astype(int))

def exposure_risk(corr,weights):
    """Normalized correlation risk proxy, not dollar VaR. Unknown pairs reject."""
    if set(weights)!=set(corr.index) or set(corr.columns)!=set(corr.index):
        raise ValueError("asset mismatch")
    m=corr.loc[list(weights),list(weights)].to_numpy(dtype=float)
    w=np.array(list(weights.values()),dtype=float)
    if not np.isfinite(m).all() or not np.isfinite(w).all() or not np.allclose(m,m.T) or not np.allclose(np.diag(m),1):
        raise ValueError("insufficient or invalid correlation")
    if np.linalg.eigvalsh(m).min() < -1e-8:
        raise ValueError("non-PSD pairwise correlation; align common samples")
    return float(np.sqrt(max(0.,w@m@w)))

def venue_depth(bids,asks):
    """Single venue snapshot, not MT5 broker liquidity; rejects crossed books."""
    b=np.asarray(bids,dtype=float);a=np.asarray(asks,dtype=float)
    if b.ndim!=2 or a.ndim!=2 or b.shape[1]!=2 or a.shape[1]!=2 or not len(b) or not len(a) or not np.isfinite(b).all() or not np.isfinite(a).all() or (b<=0).any() or (a<=0).any():
        raise ValueError("invalid depth")
    if np.any(np.diff(b[:,0])>=0) or np.any(np.diff(a[:,0])<=0) or b[0,0]>=a[0,0]:
        raise ValueError("unordered/crossed book")
    mid=(a[0,0]+b[0,0])/2
    bn=float(np.sum(b[:,0]*b[:,1]));an=float(np.sum(a[:,0]*a[:,1]))
    return {"spread_bps":float((a[0,0]-b[0,0])/mid*1e4),"notional_imbalance":(bn-an)/(bn+an),
            "bid_notional":bn,"ask_notional":an}
