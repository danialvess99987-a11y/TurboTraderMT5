# TurboTrader X — complete acceptance register
Only a tested demo validation candidate may be built; final production acceptance remains separate. Preserve v7.0 and current order/close code. All claims require actual evidence. A dependency declaration, an adapter, an offline synthetic test and a live Android integration are distinct stages.

| Requirement | Current evidence | Final acceptance |
|---|---|---|
| Global Market Radar / 8 assets | Existing Binance/Yahoo reference picks | All eight exact broker symbols, session-aware freshness, real device latency |
| Multi-Source Intelligence | Existing proxy feeds; keyless source research adapters | Licensed independent feeds, symbol/price/time reconciliation |
| Strategy Factory | 16 shadow variants | Reproducible search, multiple-testing control |
| Genetic Optimizer | Pending | Bounded population search, independent holdout |
| Machine Learning | XGBoost/Optuna offline code, CI pending | Licensed real data, stable walk-forward, model parity |
| Deep Learning | Pending | Compare against simpler baselines; reject if inferior |
| Predictive AI | Existing reference score and offline candidate | Calibrated uncertainty, forward demo results |
| Market Regime AI | Existing local heuristic | Regime validation, shift detection |
| Order Flow | Pending verified venue data | Actual bid/ask/order book, venue attribution |
| Liquidity Engine | Pending | Spread/depth/slippage verified at execution venue |
| Smart Money Analysis | Existing pattern heuristics | Objective sweep/structure definitions and holdout |
| Sentiment AI | Pending licensed data | Timestamped sources, no future leakage |
| News Intelligence | Free official release RSS adapter; calendar integration pending | Scheduled and surprise events, verified publication times |
| Correlation Engine | Pending | Aligned completed bars, dynamic exposures |
| Multi-Timeframe AI | Partial M5 and hourly proxy | Native M1/M5/M15/M30/H1 completed bars |
| Profit Optimizer | v7 research | Broker-dollar basket exits, fees, drawdown and profit/hour |
| Risk Intelligence | Existing lot/spread guards | Verified loss limits, stale data checks, broker-side protection or documented UI limitation |
| Self-Learning | Existing journal, offline candidate code | Verified fill attribution, model promotion/rollback |
| Execution Engine | Existing v6.6.1/v7 fast close | Device regression and broker fill reconciliation |
| AI Auditor | Unit tests and research reports | Immutable reproducible evaluations, independent review |
| Ta4j | Android CI passed | Device parity and licensing notices |
| TA-Lib | Android CI passed | Device parity and licensing notices |
| VectorBT | Offline code; CI failed on missing converter dependency | Run simulation, compare accounting |
| Optuna | Offline code | Successful CI and independent search evaluation |
| XGBoost | Offline code | Actual training, out-of-sample validation |
| ONNX Runtime | Offline code | Python parity then Android inference with signed verified model |
| FreqAI | Removed by owner request after repeated upstream incompatibilities | Not a release dependency; XGBoost/Optuna/ONNX research remains |
| QuantConnect LEAN | Synthetic event audit passed on run 46478464907 | Real authorized data and independent evaluation pending |
| TradingView | Manual use only under current terms | Written authorization required for automated use; otherwise remain manual, not machine-fed |
| Twelve Data | Optional only; no paid subscription required or authorized | Substitute authorized free history and broker observations; free tier only if terms and limits suffice |
| Binance | Existing REST candle feed | Venue-aware tick/depth, authorized access and rate compliance |
| Yahoo Finance | Existing reference requests | Confirm permitted machine use or substitute licensed source |
| Trading Economics | Optional only; no paid subscription required or authorized | Free official central-bank releases and calendars; timestamped event tests |
| Investing.com | Manual research only until licensed API | Authorized machine-readable access or manual reference |
| Phone execution | Existing v7 | POCO C65 benchmark, overlay clean capture, chart return, lock/reconnect and fill tests |
| App icon | User has five concepts | Selected approved icon and Android density/adaptive assets |
| Final APK | BLOCKED | Full requirements audit, passed independent tests, real-device demo, explicit release |

References: https://www.tradingview.com/policies/ ; https://twelvedata.com/docs ; https://docs.freqtrade.io/en/stable/freqai-parameter-table/ ; https://www.quantconnect.com/docs/v2/lean-cli ; https://docs.tradingeconomics.com/
No claims of profit guarantees. Unavailable credentials/data/permissions are blockers, not grounds for fabricated results. Existing v7 stable branch untouched.
