"""Private single-user research gateway. No broker credentials or order interface."""
import hmac
import json
import math
import os
import re
import sqlite3
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer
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
INTERVAL = 60
SCHEMA = {"type":"object","properties":{"assessment":{"type":"string","enum":["INSUFFICIENT","CAUTION","REVIEW"]},
         "reason":{"type":"string"}},"required":["assessment","reason"],"additionalProperties":False}
INSTRUCTIONS = ("You are an Uzbek-language quantitative research reviewer. The input is a public reference snapshot, "
    "not verified broker data. Assess data adequacy, conflicting indicators, and uncertainty. "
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
    if type(p) is not dict or set(p)!=FIELDS or type(p["version"]) is not int or p["version"]!=1 or p["source"]!="public_reference_not_broker":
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
    def do_GET(self):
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
        try:
            if not self.server.budget.reserve(now):
                return self.reply(429,{"error":"budget or interval"})
            result,usage=ask_openai(data,self.server.key)
            self.server.budget.record(now,usage)
        except Exception:
            # Do not expose API error bodies, prompts, credentials, or headers.
            return self.reply(502,{"error":"analysis unavailable"})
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
    server=HTTPServer(("127.0.0.1",8765),Handler)
    server.key,server.token,server.budget=key,token,Budget(state/"budget.sqlite3")
    server.serve_forever()

if __name__=="__main__":
    main()
