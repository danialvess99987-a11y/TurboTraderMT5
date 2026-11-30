"""Keyless public reference feeds for offline research. No subscription or trading calls."""
import requests
import pandas as pd
import xml.etree.ElementTree as ET
from providers import ProviderError, _get
from institutional_metrics import venue_depth
from datetime import datetime, timezone
import math

BINANCE_SYMBOLS={"BTCUSD":"BTCUSDT","ETHBTC":"ETHBTC"}

def crypto_depth(asset, limit=20):
    if asset not in BINANCE_SYMBOLS or limit not in (5,10,20,50,100):
        raise ValueError("unsupported reference asset/depth")
    body=_get("https://data-api.binance.vision/api/v3/depth",
              {"symbol":BINANCE_SYMBOLS[asset],"limit":limit},{})
    if not isinstance(body,dict) or "bids" not in body or "asks" not in body:
        raise ProviderError("depth unavailable")
    return {"venue":"Binance spot","symbol":BINANCE_SYMBOLS[asset],
            "received_utc":datetime.now(timezone.utc).isoformat(),
            **venue_depth(body["bids"],body["asks"])}

def parse_fed_rss(content):
    """Release headlines only, not future calendar or trading direction."""
    if len(content)>2_000_000 or b"<!DOCTYPE" in content.upper() or b"<!ENTITY" in content.upper():
        raise ProviderError("unsafe or excessive XML")
    try:
        root=ET.fromstring(content)
        output=[]
        for item in root.findall("./channel/item"):
            t=pd.to_datetime(item.findtext("pubDate"),utc=True,errors="raise")
            title=item.findtext("title")
            if not title or pd.isna(t):raise ValueError("missing metadata")
            output.append({"source":"Federal Reserve","published_utc":t.isoformat(),
                           "title":title,"url":item.findtext("link") or ""})
        return output
    except (ET.ParseError,ValueError,TypeError):
        raise ProviderError("invalid release feed") from None

def fed_releases():
    try:
        with requests.get("https://www.federalreserve.gov/feeds/press_all.xml",
                          timeout=(5,15),allow_redirects=False,stream=True) as r:
            if r.status_code!=200:raise ProviderError("release feed unavailable")
            content=bytearray()
            for chunk in r.iter_content(8192):
                content.extend(chunk)
                if len(content)>2_000_000:raise ProviderError("feed too large")
        return parse_fed_rss(bytes(content))
    except requests.RequestException:
        raise ProviderError("release feed connection failed") from None
