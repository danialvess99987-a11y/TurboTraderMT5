"""Opt-in licensed provider adapters for offline research, not Android execution.
Credentials are supplied by environment variables. No requests at import or in tests.
"""
import os
from datetime import datetime, timezone, timedelta
import requests
import pandas as pd

class ProviderError(RuntimeError):
    pass

def _get(url, params, headers):
    try:
        response=requests.get(url,params=params,headers=headers,timeout=(5,15),allow_redirects=False)
        if response.status_code!=200:
            raise ProviderError(f"provider HTTP {response.status_code}")
        return response.json()
    except (requests.RequestException, ValueError):
        raise ProviderError("provider connection or response failure") from None

def _key(name):
    key=os.environ.get(name,"").strip()
    if not key:
        raise ProviderError(f"{name} missing; authorized account required")
    return key

def twelve_history(symbol, count=1000, interval="5min", now=None):
    if interval not in {"1min","5min","15min","30min","1h"} or not 1<=count<=5000:
        raise ValueError("unsupported interval or count")
    if not symbol or len(symbol)>80:
        raise ValueError("explicit provider instrument required")
    body=_get("https://api.twelvedata.com/time_series",
              {"symbol":symbol,"interval":interval,"outputsize":count,"timezone":"UTC"},
              {"Authorization":"apikey "+_key("TWELVE_DATA_API_KEY")})
    return parse_twelve(body, symbol,interval,now or datetime.now(timezone.utc))

def parse_twelve(body,symbol,interval,now):
    minutes={"1min":1,"5min":5,"15min":15,"30min":30,"1h":60}[interval]
    if now.tzinfo is None:
        raise ValueError("aware time required")
    if not isinstance(body,dict) or body.get("status")=="error" or not isinstance(body.get("values"),list):
        raise ProviderError("missing or unauthorized series")
    meta=body.get("meta",{})
    if meta.get("symbol")!=symbol or meta.get("interval")!=interval:
        raise ProviderError("symbol/interval mismatch")
    rows=[]
    for x in body["values"]:
        try:
            t=pd.to_datetime(x["datetime"],utc=True)
            vals=[float(x[k]) for k in ("open","high","low","close")]
        except (KeyError,ValueError,TypeError):
            raise ProviderError("invalid candle") from None
        import math
        if pd.isna(t) or not all(math.isfinite(v) and v>0 for v in vals) or vals[1]<max(vals[0],vals[3]) or vals[2]>min(vals[0],vals[3]):
            raise ProviderError("invalid candle")
        if t+pd.Timedelta(minutes=minutes)<=now:
            rows.append([t,*vals])
    d=pd.DataFrame(rows,columns=["time","open","high","low","close"]).sort_values("time")
    if d.empty or d.time.duplicated().any():
        raise ProviderError("missing or duplicate completed history")
    return d.reset_index(drop=True)

def calendar_snapshot():
    """Current calendar, not a point-in-time historical feature set."""
    body=_get("https://api.tradingeconomics.com/calendar",{"importance":3,"f":"json"},
              {"Authorization":_key("TRADING_ECONOMICS_API_KEY")})
    return parse_calendar(body)

def parse_calendar(body):
    if not isinstance(body,list):
        raise ProviderError("invalid or unauthorized calendar")
    result=[]
    for x in body:
        try:
            t=pd.to_datetime(x["Date"],utc=True)
            importance=int(x["Importance"])
            name=str(x["Event"]);country=str(x["Country"])
            uid=str(x["CalendarId"])
        except (KeyError,ValueError,TypeError):
            raise ProviderError("invalid calendar event") from None
        if pd.isna(t) or not name or not uid:
            raise ProviderError("invalid calendar event")
        if importance==3:
            result.append({"id":uid,"time":t.isoformat(),"event":name,"country":country})
    return result
