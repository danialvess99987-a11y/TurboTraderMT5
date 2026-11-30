# Fusion Lab v9.0 — source review and integration scope
Sources inspected: Nyao Scalper/Straddle upstream README, .mq5 files and BSD-3-Clause LICENSE; ASQ Safe Scalping v1.20 and ExMachina SafeScalping MQL5 CodeBase descriptions (source downloads listed; full code not audited); EA31337 README and GPLv3 LICENSE; awesome-mql5-expert-advisors README and RiskManager.mqh (MIT as documented). TradingView and Autochartist client-only architecture observations from previous Structure Lab review. No upstream code or binaries incorporated; independent Kotlin implementation of general strategy concepts, not ports or reproductions. No proprietary endpoints, no license conflict from copied source.
- Nyao Scalper: directional efficiency / relative volatility / closed-bar trend. Nyao Straddle: relative volatility breakout hypothesis; actual M1 OCO, dollar offsets, trailing orders not reproduced (MT5 Android UI not equivalent). The upstream reports dependence on a single extreme event and no untouched period.
- ASQ and ExMachina: trend separation, momentum, RSI, buffered breakout and H1 agreement; no claim exact original EMA periods or full algorithm equivalence. 
- EA31337: independent strategy selection and validation rather than voting; no GPL implementation incorporated.
- Awesome MQL5: session breakout, MACD crossover, RSI recovery hypotheses. Fixed UTC window, not DST-aware sessions; existing risk and exit routines preserved. No grid or martingale.
- TradingView/Autochartist: existing MarketStructure empirical ranges and technical analysis concepts retained.
Six extra hypotheses join three existing ScalpResearch candidates in chronological cost-stressed train/validation/holdout selection. Only closed reference bars; 144 contiguous M5 bars for new hypotheses; completed H1 aggregates. Source timestamps fixed to evaluation wall clock for closed-bar cutoff. No new order taps; default research mode remains observation-only. Existing Android fast-close unchanged. Existing Python replay and champion/challenger remain external; no live integration of every upstream feature. Actual tick/fill/commission data and forward demo validation still required. 
Sources:
https://github.com/elrizwiraswara/nyao_scalper_mt5
https://www.mql5.com/en/code/71189
https://www.mql5.com/en/code/70052
https://github.com/EA31337/EA31337
https://github.com/abebr/awesome-mql5-expert-advisors
