# TurboTrader v6 modernization

Stage 1 implemented: independent reference-feed publication, deterministic radar-first coordination (including wait states), symbol-scoped confirmation, four causal research strategies and cost-aware historical simulation on completed contiguous M5 reference bars. Existing user settings are retained, including auto-switch off / local-only. Auto-switch on now means radar-first and no local order while a different target is pending or direction disagrees. A 74-point radar minimum is the existing threshold, not a win probability.

Research sample is a short diagnostic, not independent strategy validation or live profitability. Assumed 5 bps costs are illustrative and not measured broker costs; no automatic weights are learned from this sample. Reference instruments may differ from Exness. Current Android UI execution, broker fill verification, native SL/TP, latency, actual account-specific backtests and durable realized-result journal remain unqualified.

Next acceptance milestones:
1. Device regression fixtures for each MT5 screen, navigation and no duplicate action, p50/p95 latency and power.
2. Broker-consistent historical data and cost model, longer walk-forward validation and holdout, paper simulation.
3. Execution acknowledgement and per-position ownership; broker-side protection; audit and recovery.
4. Realized-result journal and statistical learning with out-of-sample checks.
5. Demo integration, documented metrics and APK packaging. No guarantee of gains or instantaneous fills.

## Stage 2 / 6.1
PredictiveEngine: fixed consensus, earlier completed M5 reference samples, Bayesian smoothing and Wilson interval; descriptive only, not calibrated live win probability. ExecutionEngine: tracks requested gestures and matching visible exposure on Trade; no broker ticket ID or ownership confirmation. LearningEngine: bounded local deduplication of timestamped closed-history observations on selected Positions tab; no verified account/strategy attribution, no automatic weight/lot updates. RiskEngine: existing thresholds centralized; break-even and balance-relative configured loss diagnostics. No account gating. Device and real-data testing still needed; actual execution time and native SL/TP unqualified.

## 6.2 isolated window vision
Android 14+ uses AccessibilityService.takeScreenshotOfWindow for a single foreground MT5 application window. The panel remains visible during ordinary scans. Full-display coordinates are restored without scaling, and the obsolete overlay-region OCR exclusion is removed. Older Android and separate dialog surfaces use a short clean-display capture lease, which can briefly hide the panel. Gesture pass-through retains the existing behavior. Device validation is required for OEM screenshot geometry, dialog coverage, and latency. No trading settings or strategy logic changed.
