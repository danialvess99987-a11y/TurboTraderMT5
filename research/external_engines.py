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
    # Existing causal validator, plus require UTC 5-minute grid and volume for FreqAI.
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

def prepare_freqai(raw,out,pair,synthetic,exchange="kraken"):
    if exchange not in ("kraken","coinbase","binance"):
        raise ValueError("unsupported exchange")
    if exchange=="coinbase" and pair!="BTC/USDT":
        raise ValueError("pair not verified for Coinbase")
    if pair not in ("BTC/USDT","ETH/BTC"):
        raise ValueError("spot reference pairs only")
    d=validate(raw)
    if not synthetic and ("volume" not in raw or d.volume.le(0).all()):
        raise ValueError("actual reference volume required")
    if synthetic:d["volume"]=100.0
    out=Path(out);out.mkdir(parents=True,exist_ok=True)
    data=out/"data";data.mkdir(exist_ok=True)
    rows=[[int(t.timestamp()*1000),float(o),float(h),float(l),float(c),float(v)]
          for t,o,h,l,c,v in d[["time","open","high","low","close","volume"]].itertuples(index=False,name=None)]
    (data/(pair.replace("/","_")+"-5m.json")).write_text(json.dumps(rows))
    strategy=out/"strategies";strategy.mkdir(exist_ok=True)
    shutil.copyfile(ROOT/"freqai_strategy.py",strategy/"TurboFreqAI.py")
    quote=pair.split("/")[1]
    start=(d.time.iloc[0]+pd.Timedelta(days=4)).strftime("%Y%m%d")
    end=(d.time.iloc[-1]+pd.Timedelta(minutes=5)).strftime("%Y%m%d")
    if start>=end:raise ValueError("at least five days of completed data required")
    cfg={"dry_run":True,"trading_mode":"spot","max_open_trades":1,"stake_currency":quote,
         "stake_amount":0.01 if quote=="BTC" else 100,"dry_run_wallet":1 if quote=="BTC" else 1000,
         "tradable_balance_ratio":.99,"timeframe":"5m","dataformat_ohlcv":"json",
         "exchange":{"name":exchange,"key":"","secret":"","pair_whitelist":[pair],"pair_blacklist":[]},
         "pairlists":[{"method":"StaticPairList"}],"entry_pricing":{"price_side":"same","use_order_book":False},
         "exit_pricing":{"price_side":"other","use_order_book":False},"unfilledtimeout":{"entry":10,"exit":10},
         "freqai":{"enabled":True,"train_period_days":3,"backtest_period_days":1,"identifier":"turbo-reference",
         "feature_parameters":{"include_timeframes":["5m"],"include_corr_pairlist":[],"label_period_candles":3,
          "include_shifted_candles":2,"indicator_periods_candles":[10,20]},
         "data_split_parameters":{"test_size":.2,"shuffle":False},"model_training_parameters":{"n_estimators":30,"verbosity":-1,"n_jobs":1}}}
    (out/"config.json").write_text(json.dumps(cfg,indent=2))
    return start+"-"+end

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
    p.add_argument("engine",choices=["freqai","lean"])
    p.add_argument("--csv",type=Path)
    p.add_argument("--synthetic",action="store_true")
    p.add_argument("--out",type=Path,required=True)
    p.add_argument("--pair",default="BTC/USDT")
    p.add_argument("--exchange",choices=["kraken","binance"],default="kraken")
    p.add_argument("--lean-data",type=Path)
    p.add_argument("--cost-bps",type=float,default=10.)
    p.add_argument("--prepare-only",action="store_true")
    a=p.parse_args()
    if a.synthetic==(a.csv is not None):p.error("choose exactly one source")
    if not math.isfinite(a.cost_bps) or a.cost_bps<0:p.error("invalid costs")
    raw=smoke_data(2304) if a.synthetic else pd.read_csv(a.csv)
    out=a.out.resolve();out.mkdir(parents=True,exist_ok=True)
    if a.engine=="freqai":
        timerange=prepare_freqai(raw,out,a.pair,a.synthetic,a.exchange)
        image="freqtradeorg/freqtrade:stable_freqai"
        cmd=["docker","run","--rm","--cpus","2","--memory","4g","-v",str(out)+":/freqtrade/user_data",image,
             "backtesting","--config","/freqtrade/user_data/config.json","--strategy","TurboFreqAI",
             "--strategy-path","/freqtrade/user_data/strategies","--datadir","/freqtrade/user_data/data",
             "--freqaimodel","LightGBMRegressor","--timerange",timerange,"--fee",str(a.cost_bps/20000),"--cache","none"]
    else:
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
