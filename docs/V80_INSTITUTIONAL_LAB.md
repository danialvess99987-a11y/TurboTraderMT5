# Institutional X v8.0 Lab RC1 — scope and promotion gates

Baseline: a52714cc61705819f420af002bc62598881d2625. New branch only. No order/close/Accessibility, lot, TP/SL, strategy mode or existing candidate selection changes. Shadow lab is a report, not live signal. Existing modes keep their behavior. Java libraries: org.ta4j:ta4j-core:0.15 (MIT) and com.tictactec:ta-lib:0.4.0 (BSD). Calls to EMA, RSI and ATR are exercised by tests; no vendor source copied. Check full dependency/license notices before distribution.

## Implemented in this candidate
- 16 deterministic research variants over four families, per asset, causal features.
- Actual Ta4j and TA-Lib calls, chronological train/validation/test, boundary purge, gap handling, 5/10 bp hypothetical costs, PF and mean gates, per-bar cache.
- Existing eight-asset feeds, PROFIT mode and execution unchanged. Main activity diagnostics show X LAB.
- Synthetic tests only; not a profitability claim.

## Promotion gates / remaining work (not implemented)
1. Licensed market data: exact MT5 broker instrument, bid/ask ticks, timestamps, spread, swaps, commissions, latency and actual fills; independent provider checks. No TradingView scraping.
2. Historical data collection across months and regimes, walk-forward and final untouched dataset; multiple-testing adjustment, realistic basket-dollar exits, execution simulation, stress and drawdown. Current one-bar reference returns are not those exits. 5/10 bp costs are assumptions, not broker costs; small samples and serial dependence invalidate naive CI interpretation.
3. Research on VPS with isolated FreqAI, LEAN, VectorBT, Optuna, XGBoost; verify licenses and runtime compatibility; versioned models and feature schema, export ONNX only after parity tests; on-device inference optional. No FreqAI, deep learning, genetic search, LEAN, VectorBT, Optuna, XGBoost or ONNX runtime included in this RC.
4. Add verified news calendar/sentiment, multi-provider reconciliation, broker-specific order flow and liquidity where licensed, cross-asset correlations and multi-timeframe features. Existing reference feed is not a broker order book.
5. Broker-native SL/TP or explicitly measured UI exit limitations, execution reconciliation by ticket and account, idempotence, journal true fills and costs. Do not modify current fast close without independent device regression tests.
6. Shadow forward test, out-of-sample costs, profit per hour, profit factor, expectancy, max drawdown, worst tail and stability. No automatic promotion or parameter change until independent validation and owner review. No promised profit. Android phone performance, network behavior, resource use and real device tests must be measured before release.
