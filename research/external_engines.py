"""Prepare and run offline third-party research engines. No brokerage credentials or live commands."""
import argparse
import json
import math
import os
from pathlib import Path
import subprocess
import tempfile
import shutil
import pandas as pd
from research_lab import features, smoke_data

ROOT=Path(__file__).resolve().parent
def validate(raw):
    # Existing causal validator and UTC five-minute grid.
    features(raw)
    d=raw.copy()
    d["time"]=pd.to_datetime(d.time,utc=True)
    if (d.time.dt.minute%5!=0).any() or (d.time.dt.second!=0).any():
        raise ValueError("not on M5 grid")
    if "volume" not in d:
        d["volume"]=0.0
    d["volume"]=pd.to_numeric(d.volume,errors="raise")
    if not all(math.isfinite(v) and v>=0 for v in d.volume):
        raise ValueError("bad volume")
    return d

def prepare_lean(raw,out,cost):
    d=validate(raw);out=Path(out);out.mkdir(parents=True,exist_ok=True)
    for date,rows in d.groupby(d.time.dt.strftime("%Y%m%d")):
        f=rows[["time","open","high","low","close"]].copy()
        f["time"]=f.time.dt.strftime("%Y-%m-%d %H:%M:%S")
        f.to_csv(out/(date+".csv"),index=False)
    return {"start":d.time.iloc[0].strftime("%Y%m%d"),"end":d.time.iloc[-1].strftime("%Y%m%d"),"cost-bps":str(cost)}

def command(args,timeout):
    subprocess.run(args,check=True,timeout=timeout)

def main():
    p=argparse.ArgumentParser()
    p.add_argument("engine",choices=["lean"])
    p.add_argument("--csv",type=Path)
    p.add_argument("--synthetic",action="store_true")
    p.add_argument("--out",type=Path,required=True)
    p.add_argument("--lean-data",type=Path)
    p.add_argument("--cost-bps",type=float,default=10.)
    p.add_argument("--prepare-only",action="store_true")
    a=p.parse_args()
    if a.synthetic==(a.csv is not None):p.error("choose exactly one source")
    if not math.isfinite(a.cost_bps) or a.cost_bps<0:p.error("invalid costs")
    raw=smoke_data(2304) if a.synthetic else pd.read_csv(a.csv)
    out=a.out.resolve();out.mkdir(parents=True,exist_ok=True)
    params=prepare_lean(raw,out/"input",a.cost_bps)
    image="quantconnect/lean:latest"
    shutil.copyfile(ROOT/"lean_algorithm.py",out/"algorithm.py")
    cfg={"environment":"backtesting","algorithm-type-name":"TurboLeanAudit","algorithm-language":"Python",
     "algorithm-location":"/TurboRun/algorithm.py","data-folder":"/Data","debugging":False,
     "job-user-id":"0","api-access-token":"","parameters":params,
     "log-handler":"QuantConnect.Logging.CompositeLogHandler","messaging-handler":"QuantConnect.Messaging.Messaging",
     "job-queue-handler":"QuantConnect.Queues.JobQueue","api-handler":"QuantConnect.Api.Api",
     "map-file-provider":"QuantConnect.Data.Auxiliary.LocalDiskMapFileProvider",
     "factor-file-provider":"QuantConnect.Data.Auxiliary.LocalDiskFactorFileProvider",
     "data-provider":"QuantConnect.Lean.Engine.DataFeeds.DefaultDataProvider",
     "object-store":"QuantConnect.Lean.Engine.Storage.LocalObjectStore",
     "environments":{"backtesting":{"live-mode":False,
       "setup-handler":"QuantConnect.Lean.Engine.Setup.BacktestingSetupHandler",
       "result-handler":"QuantConnect.Lean.Engine.Results.BacktestingResultHandler",
       "data-feed-handler":"QuantConnect.Lean.Engine.DataFeeds.FileSystemDataFeed",
       "real-time-handler":"QuantConnect.Lean.Engine.RealTime.BacktestingRealTimeHandler",
       "history-provider":["QuantConnect.Lean.Engine.HistoricalData.SubscriptionDataReaderHistoryProvider"],
       "transaction-handler":"QuantConnect.Lean.Engine.TransactionHandlers.BacktestingTransactionHandler"}}}
    (out/"config.json").write_text(json.dumps(cfg,indent=2))
    if not a.lean_data and not a.prepare_only:p.error("local LEAN Data directory required")
    data=(a.lean_data or out/"data").resolve()
    (out/"results").mkdir(exist_ok=True)
    cmd=["docker","run","--rm","--network","none","--cpus","2","--memory","4g",
         "-v",str(out)+":/TurboRun","-v",str(out/"input")+":/TurboInput:ro",
         "-v",str(data)+":/Data:ro","-v",str(out/"results")+":/Results",image,
         "--config","/TurboRun/config.json","--data-folder","/Data","--results-destination-folder","/Results"]
    status={"engine":a.engine,"synthetic":a.synthetic,"promotion_allowed":False,"executed":False}
    (out/"status.json").write_text(json.dumps(status,indent=2))
    if not a.prepare_only:
        command(["docker","pull",image],900)
        digest=subprocess.check_output(["docker","image","inspect","--format","{{.Id}}",image],text=True).strip()
        cmd[cmd.index(image)]=digest
        command(cmd,900)
        status.update({"executed":True,"image_id":digest})
        (out/"status.json").write_text(json.dumps(status,indent=2))
if __name__=="__main__":main()
