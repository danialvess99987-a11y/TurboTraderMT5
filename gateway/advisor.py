"""Private single-user research gateway. No broker credentials or order interface."""
import hmac
import json
import math
import os
import re
import sqlite3
import time
import tempfile
import csv
import io
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock
from pathlib import Path

MODEL = "gpt-5.4-mini"
SYMBOLS = {"BTCUSD","ETHBTC","XAUUSD","USOIL","XAGUSD","EURUSD","USDJPY","GBPUSD"}
FIELDS = {"version","source","symbol","observed_at_ms","score","atr_pct","rsi","adx","trend"}
MAX_REQUEST = 2048
MAX_RESPONSE = 65536
MAX_OUTPUT = 256
# Conservative local request reservation, not a provider billing guarantee.
DAILY_CALLS = 20
LIFETIME_CALLS = 1000
INTERVAL = 6
SCHEMA = {"type":"object","properties":{"assessment":{"type":"string","enum":["INSUFFICIENT","CAUTION","REVIEW"]},
         "reason":{"type":"string"}},"required":["assessment","reason"],"additionalProperties":False}
INSTRUCTIONS = ("You are an Uzbek-language quantitative research reviewer. The input is a public reference, operator-supplied MT5 history, sampled MT5 screen quotes (incomplete, OCR-derived), or mt5_screen_visual (approximate visible chart pixels, no verified timestamps; advisory only), "
    "not independently verified broker data or fills. Assess data adequacy, conflicting indicators, and uncertainty. "
    "Never invent live prices, strategy performance, or news. Do not issue buy/sell instructions, "
    "targets, position sizes, or trading orders. Explain briefly in Uzbek; reason at most 600 characters.")

def unique(pairs):
    out={}
    for k,v in pairs:
        if k in out: raise ValueError("duplicate field")
        out[k]=v
    return out

def decode(raw):
    return json.loads(raw,object_pairs_hook=unique,parse_constant=lambda _: (_ for _ in ()).throw(ValueError("nonfinite")))

def validate(raw, now_ms):
    if not isinstance(raw,bytes) or not 0<len(raw)<=MAX_REQUEST:
        raise ValueError("request size")
    p=decode(raw)
    if type(p) is not dict or set(p)!=FIELDS or type(p["version"]) is not int or p["version"]!=1 or p["source"] not in ("public_reference_not_broker","mt5_history_operator_supplied","mt5_screen_sampled","mt5_screen_visual"):
        raise ValueError("schema")
    if type(p["symbol"]) is not str or p["symbol"] not in SYMBOLS:
        raise ValueError("symbol")
    ts=p["observed_at_ms"]
    if type(ts) is not int or ts<=0 or not 0<=now_ms-ts<=360000:
        raise ValueError("stale")
    if type(p["score"]) is not int or not 0<=p["score"]<=100 or type(p["trend"]) is not int or p["trend"] not in (-1,0,1):
        raise ValueError("integer range")
    for k,cap in (("atr_pct",100),("rsi",100),("adx",100)):
        v=p[k]
        if type(v) not in (int,float) or not 0<=v<=cap or not math.isfinite(v):
            raise ValueError("indicator range")
    return p

class Budget:
    def __init__(self,path):
        self.path=path
        with sqlite3.connect(path,timeout=5) as c:
            c.execute("CREATE TABLE IF NOT EXISTS calls (ts INTEGER NOT NULL)")
            c.execute("CREATE TABLE IF NOT EXISTS usage (ts INTEGER NOT NULL, input_tokens INTEGER, output_tokens INTEGER)")
    def reserve(self,now):
        with sqlite3.connect(self.path,timeout=5,isolation_level=None) as c:
            c.execute("BEGIN IMMEDIATE")
            total,last=c.execute("SELECT count(*),max(ts) FROM calls").fetchone()
            day=c.execute("SELECT count(*) FROM calls WHERE ts>=?",(now//86400*86400,)).fetchone()[0]
            if total>=LIFETIME_CALLS or day>=DAILY_CALLS or (last is not None and now-last<INTERVAL):
                c.rollback()
                return False
            c.execute("INSERT INTO calls VALUES(?)",(now,))
            c.commit()
            return True
    def status(self,now):
        with sqlite3.connect(self.path,timeout=5) as c:
            day=c.execute("SELECT count(*) FROM calls WHERE ts>=?",(now//86400*86400,)).fetchone()[0]
            a,b=c.execute("SELECT coalesce(sum(input_tokens),0),coalesce(sum(output_tokens),0) FROM usage").fetchone()
        return {"daily_calls":day,"daily_limit":DAILY_CALLS,"input_tokens":a,"output_tokens":b}
    def record(self,now,usage):
        a,b=usage.get("input_tokens"),usage.get("output_tokens")
        if type(a) is int and type(b) is int and a>=0 and b>=0:
            with sqlite3.connect(self.path,timeout=5) as c:
                c.execute("INSERT INTO usage VALUES(?,?,?)",(now,a,b))

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):
        return None

def build_request(data):
    return {"model":MODEL,"store":False,"instructions":INSTRUCTIONS,
        "input":json.dumps(data,separators=(",",":"),ensure_ascii=True),
        "reasoning":{"effort":"low"},"max_output_tokens":MAX_OUTPUT,
        "text":{"format":{"type":"json_schema","name":"market_review","strict":True,"schema":SCHEMA}}}

def parse_response(raw):
    response=decode(raw)
    if response.get("status")!="completed":
        raise ValueError("incomplete response")
    items=[]
    for item in response.get("output",[]):
        if item.get("type")=="message":
            for part in item.get("content",[]):
                if part.get("type")=="refusal": raise ValueError("refusal")
                if part.get("type")=="output_text": items.append(part.get("text"))
    if len(items)!=1 or type(items[0]) is not str:
        raise ValueError("missing output")
    result=decode(items[0])
    if type(result) is not dict or set(result)!={"assessment","reason"} or result["assessment"] not in ("INSUFFICIENT","CAUTION","REVIEW") or type(result["reason"]) is not str or not 1<=len(result["reason"].strip())<=600:
        raise ValueError("invalid output")
    return result,response.get("usage",{})

def ask_openai(data,key):
    request=urllib.request.Request("https://api.openai.com/v1/responses",
        data=json.dumps(build_request(data),separators=(",",":")).encode(),
        headers={"Authorization":"Bearer "+key,"Content-Type":"application/json"},method="POST")
    # No redirects, retries, user-supplied URLs, or tools.
    opener=urllib.request.build_opener(NoRedirect(),urllib.request.ProxyHandler({}))
    with opener.open(request,timeout=18) as res:
        raw=res.read(MAX_RESPONSE+1)
    if len(raw)>MAX_RESPONSE: raise ValueError("oversized upstream reply")
    return parse_response(raw)

HISTORY_MAX=512*1024
HISTORY_HEADER="symbol,time_utc_ms,open,high,low,close"
HISTORY_STEP=300000
def history_symbol(raw):
    if not isinstance(raw,str) or not re.fullmatch(r"[A-Z]{5,6}M?",raw):
        raise ValueError("symbol")
    if raw.removesuffix("M") not in SYMBOLS:
        raise ValueError("symbol")
    return raw

def validate_history(raw,symbol,now):
    symbol=history_symbol(symbol)
    if not isinstance(raw,bytes) or not 0<len(raw)<=HISTORY_MAX:
        raise ValueError("size")
    lines=raw.decode("ascii").splitlines()
    if not lines or lines[0]!=HISTORY_HEADER or not 20<=len(lines)-1<=1500:
        raise ValueError("header or count")
    last=0
    for line in lines[1:]:
        if len(line)>256: raise ValueError("row")
        v=line.split(",")
        if len(v)!=6 or v[0].upper()!=symbol or not re.fullmatch(r"[0-9]{1,16}",v[1]):
            raise ValueError("row")
        ts=int(v[1])
        if ts<=last or ts%HISTORY_STEP or ts>now-HISTORY_STEP:raise ValueError("time")
        if not all(re.fullmatch(r"[0-9]+(?:\.[0-9]+)?",x) for x in v[2:]):raise ValueError("number")
        o,h,l,c=map(float,v[2:])
        if not all(math.isfinite(x) and x>0 for x in (o,h,l,c)) or h<max(o,c) or l>min(o,c) or h<l:
            raise ValueError("OHLC")
        last=ts
    if not HISTORY_STEP<=now-last<=2*HISTORY_STEP:raise ValueError("stale")
    return last

def save_history(directory,symbol,raw,now):
    last=validate_history(raw,symbol,now)
    path=directory/(symbol+".csv")
    if path.exists():
        old=path.read_bytes()
        if len(old)>HISTORY_MAX:raise ValueError("existing oversized")
        try:
            previous=int(old.splitlines()[-1].split(b",")[1])
        except (ValueError,IndexError):raise ValueError("existing invalid")
        if previous>last:raise ValueError("rollback")
    fd,tmp=tempfile.mkstemp(dir=directory)
    try:
        with os.fdopen(fd,"wb") as f:
            f.write(raw);f.flush();os.fsync(f.fileno())
        os.replace(tmp,path)
    finally:
        if os.path.exists(tmp):os.unlink(tmp)

class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass
    def setup(self):
        super().setup()
        self.connection.settimeout(8)
    def reply(self,code,obj):
        body=json.dumps(obj,ensure_ascii=True,separators=(",",":")).encode()
        self.send_response(code)
        self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(body)))
        self.send_header("Cache-Control","no-store")
        self.end_headers()
        self.wfile.write(body)
    def history_route(self):
        m=re.fullmatch(r"/v1/history/([A-Z]{5,6}M?)",self.path)
        if not m:return None
        try:return history_symbol(m.group(1))
        except ValueError:return None
    def authorized(self,token):
        return bool(token) and hmac.compare_digest(self.headers.get("Authorization","").encode(),("Bearer "+token).encode())
    def do_GET(self):
        symbol=self.history_route()
        if symbol:
            if not self.authorized(self.server.token):return self.reply(401,{"error":"unauthorized"})
            try:
                path=self.server.history_dir/(symbol+".csv")
                if not path.is_file() or path.stat().st_size>HISTORY_MAX:raise ValueError("missing")
                raw=path.read_bytes()
                validate_history(raw,symbol,int(time.time()*1000))
            except (OSError,ValueError,OverflowError):return self.reply(503,{"error":"fresh MT5 history unavailable"})
            self.send_response(200)
            self.send_header("Content-Type","text/csv; charset=utf-8")
            self.send_header("Content-Length",str(len(raw)))
            self.send_header("Cache-Control","no-store")
            self.end_headers()
            self.wfile.write(raw)
            return
        if self.path=="/healthz":
            return self.reply(200,{"status":"ready","model":MODEL,"paid_api_verified":False})
        if self.path=="/v1/status":
            if not hmac.compare_digest(self.headers.get("Authorization","").encode(),("Bearer "+self.server.token).encode()):
                return self.reply(401,{"error":"unauthorized"})
            try:
                return self.reply(200,{"status":"ready","model":MODEL,**self.server.budget.status(int(time.time()))})
            except (sqlite3.Error,OSError):
                return self.reply(503,{"error":"status unavailable"})
        return self.reply(404,{"error":"not found"})
    def do_POST(self):
        symbol=self.history_route()
        if symbol:
            if not self.authorized(self.server.history_token):return self.reply(401,{"error":"unauthorized"})
            try:
                size=self.headers.get("Content-Length","")
                if self.headers.get("Transfer-Encoding") is not None or not re.fullmatch(r"[0-9]{1,6}",size) or not 0<int(size)<=HISTORY_MAX or self.headers.get_content_type()!="text/csv":raise ValueError("request")
                raw=self.rfile.read(int(size))
                if len(raw)!=int(size):raise ValueError("partial")
                save_history(self.server.history_dir,symbol,raw,int(time.time()*1000))
            except (ValueError,OverflowError,OSError):return self.reply(400,{"error":"invalid or stale history"})
            return self.reply(200,{"status":"accepted"})
        if self.path!="/v1/analysis":
            return self.reply(404,{"error":"not found"})
        if not hmac.compare_digest(self.headers.get("Authorization","").encode(),("Bearer "+self.server.token).encode()):
            return self.reply(401,{"error":"unauthorized"})
        try:
            size=self.headers.get("Content-Length","")
            if self.headers.get("Transfer-Encoding") is not None or not re.fullmatch(r"[0-9]{1,4}",size) or not 0<int(size)<=MAX_REQUEST or self.headers.get_content_type()!="application/json":
                raise ValueError("request")
            raw=self.rfile.read(int(size))
            if len(raw)!=int(size): raise ValueError("partial")
            data=validate(raw,int(time.time()*1000))
        except (ValueError,TypeError,OverflowError,OSError):
            return self.reply(400,{"error":"invalid snapshot"})
        now=int(time.time())
        if not self.server.analysis_lock.acquire(blocking=False):
            return self.reply(429,{"error":"analysis in progress"})
        try:
            if not self.server.budget.reserve(now):
                return self.reply(429,{"error":"budget or interval"})
            result,usage=ask_openai(data,self.server.key)
            self.server.budget.record(now,usage)
        except Exception:
            # Do not expose API error bodies, prompts, credentials, or headers.
            return self.reply(502,{"error":"analysis unavailable"})
        finally:
            self.server.analysis_lock.release()
        return self.reply(200,result)

def main():
    os.umask(0o077)
    key=os.environ.get("OPENAI_API_KEY","")
    token=os.environ.get("TURBO_GATEWAY_TOKEN","")
    if not key.startswith("sk-") or not re.fullmatch(r"[A-Za-z0-9_.-]{32,128}",token) or token.startswith("sk-"):
        raise SystemExit("Missing private gateway credentials")
    state=Path(os.environ.get("TURBO_STATE_DIR",str(Path.home()/".local/state/turbotrader-gpt")))
    state.mkdir(parents=True,exist_ok=True,mode=0o700)
    if state.is_symlink() or state.stat().st_uid!=os.getuid() or state.stat().st_mode&0o077:
        raise SystemExit("State directory must be private")
    server=ThreadingHTTPServer(("127.0.0.1",8765),Handler)
    server.key,server.token,server.budget=key,token,Budget(state/"budget.sqlite3")
    server.analysis_lock=Lock()
    history_token=os.environ.get("TURBO_HISTORY_WRITE_TOKEN","")
    if history_token and (not re.fullmatch(r"[A-Za-z0-9_.-]{32,128}",history_token) or history_token==token or history_token.startswith("sk-")):
        raise SystemExit("Invalid history writer token")
    history_dir=state/"history"
    history_dir.mkdir(mode=0o700,exist_ok=True)
    if history_dir.is_symlink() or history_dir.stat().st_uid!=os.getuid() or history_dir.stat().st_mode&0o077:
        raise SystemExit("History directory must be private")
    server.history_dir,server.history_token=history_dir,history_token
    server.serve_forever()

if __name__=="__main__":
    main()
