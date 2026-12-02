# Fusion X8 — mandatory ten-pass quality protocol and zero-based audit

Owner directive 2026-12-02: re-audit all source code from zero; every defect/fix must be checked ten times. Do not add unrelated features while P0 close incident is unresolved.

## Ten required checks for every correction
1. Trace owner requirement to an explicit acceptance condition and exact commit.
2. Inspect the root cause and call chain, not only the changed line.
3. Verify correct UI/app/window identity and real device fixture compatibility.
4. Test normal behavior and exact boundary values.
5. Test missing, contradictory, stale and malformed evidence.
6. Test cancellation, timeout, concurrency and delayed callbacks.
7. Test wrong-target, duplicate and partial action reconciliation.
8. Verify no unauthorized settings changes, unrelated regression or hidden dependency.
9. Execute the complete JVM unit suite ten times without test-output reuse, retain logs/XML; build the exact APK.
10. Independent reviewer (Claude or human) plus physical Android demo device acceptance. Record actual observations and latency, including failed attempts. If not done, mark pending; never imply CI success equals device acceptance.

Ten repeated JVM runs are necessary but not sufficient. A single failed run blocks APK build. No false claim of ten physical tests. Test each relevant real device scenario ten times before release acceptance (including -6 group threshold, manual positions, close menu, partial closure, retries, return chart). Never use real funds as a test fixture. Owner must approve any change to trade preferences or release to main.

## Zero-based audit initial verified findings (base 5ee5a8f; not full audit completion)
- P0 loss limit drift: previously inferred counts alter group threshold. Set group loss ceiling to configured per-position SL × configured batch size, irrespective of OCR count. Existing 2 × 3 = 6; no saved preference changed.
- P0 signed badge and account total: user screenshots show -7.17 on chart and actual Trade UI -0.86 USD / -0.41 USD. Exact menu labels and distinct losing-only action. Text fixtures are transcribed; physical OCR/gestures unverified.
- P0 live input mismatch: TurboEngine.kt MarketIntelEngine uses Binance and Yahoo, not OANDA-only. X8 TradingView path is diagnostic; no verified strategy integration.
- P0 execution reconciliation: Mt5AccessibilityService.kt increments tradesExecutedCount on gesture dispatch, not verified broker execution. Delayed gesture can outlive window/session. Need separately verified order outcomes.
- P0 settings: MainActivity.kt initial spinner selection and service connection force defaults/ordersPerSignal=3. Must preserve owner configuration and explicitly distinguish user actions from initialization.
- P0 close lifecycle: strict empty-state evidence missing on actual device; timeout and partial closure/retry/confirmation must be tested; no guarantee of execution or fixed realized loss.
- P1 capture lease synchronized callback includes full analysis; legacy native screenshot watchdog can expire before physical drain. Need race/lifecycle audit and actual latency benchmark.
- P1 overlay: XRay requested state is not confirmed compositor visibility; overlay grows across diagnostics. Need verified geometry and UI testing.
- P1 visual calibration: pixel candidates and spatial anchors are not independently confirmed plot/candle evidence. MTF and indicator data are diagnostic only.
- P1 strategy: source provenance, fresh quotes, exact mapping, spread/costs, historical evidence, out-of-sample demo performance and PnL history not established end-to-end.

## Full source review ledger
Inventory exact pinned candidate using git ls-files in CI artifact. Audit every tracked Kotlin/Java, XML, Gradle, workflow, manifest, config, test, dependency and docs file. For each record path, SHA, reviewed lines, findings, requirement links, severity, repair/test evidence, reviewer, unresolved items. No claims of complete coverage until ledger reconciles all tracked files. Start with P0 trade path, configuration, capture and source provenance; then navigation, chart/indicators, ranking, execution and lifecycle. Separate independent review and physical demo evidence required.


## Audit ledger — runtime settings P0 follow-up
- MainActivity.kt: entire file reviewed; initialization previously registered Spinner callbacks at fixed defaults (TP, SL, mode, confidence, max lot, cooldown). Replaced with explicit-choice dialog displaying current runtime value, no mutation on construction or dismissal. Removed forced ordersPerSignal write from panel launch.
- Mt5AccessibilityService.kt: reviewed service connection and order burst/settings call sites; removed forced config write on reconnect. Legacy execution still hardcodes three orders; actual count and result reconciliation remain unresolved and must be addressed together. No new trading behavior authorized.
- FloatingOverlayService.kt: reviewed START/STOP, mode/TP toggles and overlay; explicit mode/TP toggles retained. Runtime preferences still not persisted across process death; this follow-up only prevents view/reconnect resets. Persistence and synchronization require separate audited work.
- FusionOwnerChoice.kt: pure mapping; unknown current value shown without replacing it, invalid selection cannot mutate configuration. New JVM tests; Android dialog/recreation tests and independent review pending.

## Audit ledger — legacy gesture evidence P0
- Reviewed legacy burst call chain and direct/deferred gesture dispatch. Removed false broker-open counter and inferred order count from Android gesture acceptance. Main UI now distinguishes sent/completed Android gestures from unknown broker execution. No ticket correlation adapter exists; do not claim full reconciliation.
- Added epoch invalidation on STOP/START/interruption/destruction, exact MT5 foreground/window checks, and callback-driven serial gesture dispatch. Native order gesture ownership retained through timeout until callback/rejection. If callback never arrives, visible unresolved state persists; this is not automatic recovery. Existing three-order policy, same-window chart changes, delayed close gesture result, durable journal and broker receipt matching remain unresolved. No new account/settings changes.
- Unit tests cover run epoch invalidation; physical tests must validate callbacks, wrong window, partial broker execution and restart. Ten JVM runs required. Independent Claude and device acceptance pending.
