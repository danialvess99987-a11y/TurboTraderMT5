# Claude Code — TurboTrader Fusion X8 / Android

## NEW MANDATORY REQUIREMENT — OANDA SOURCE ONLY (2026-12-02)

Owner uploaded TradingView Android symbol-search screenshot: XAUUSD appears at ICE, Vantage, FOREXCOM, OANDA, Capital.com, FXCM, IC, and crypto perpetual pairs. **The scan must select ONLY the OANDA row for every configured TradingView asset.** Example: `OANDA:XAUUSD`; `ICE:XAUUSD`, `FOREXCOM:XAUUSD`, `VANTAGE:XAUUSD`, bare `XAUUSD` are not valid confirmed TV chart sources. Require exact provider+symbol within the same result row and a fresh provider-confirmed CHART view. Never infer a row from hard-coded screen coordinates or select an alternative data vendor when OANDA lacks a symbol. Log source unavailable and allow other available instruments to be scanned. **MT5 execution instrument may be Exness or another broker; only TradingView analysis source is OANDA.** Do not assume OANDA has every one of the eight original assets (availability must be verified individually).

## NEW MANDATORY REQUIREMENT — CHART AUTO-FIT TV AND MT5

Robot must adapt the visible chart area for its own screenshot-based analysis on every necessary chart open/timeframe switch, not rely on fixed candle x/y positions. Measure chart plotting bounds, last candle, candle count/spacing, vertical price margins, occlusion and scale-label visibility. Prefer TradingView Auto price scale / reset price scale, MT5 Android chart scaling, and verified bounded pan/pinch zoom ONLY when a fresh chart and source/timeframe have been confirmed. Do not alter trading/account/risk settings. The pure `FusionChartFitPlanner` and `FusionChartFitSession` do not authorize blind gestures; implement actual on-device screenshot measurement and UI control adapter with verify-after-adjustment tests. Preserve user chart layout/settings when feasible. Never infer true OANDA source from the displayed base ticker alone.

Reiterate on EVERY Claude task: NO hidden daily trade quotas, no demo/real account locks, no stealth lot/trade-count limits, no unauthorized cooldowns; correctness checks for unknown UI, stale data, broker rules and duplicate orders are still required.

This repository is a user-owned Android 15 trading assistant. ChatGPT is the chief architect/reviewer; Claude Code is the independent implementation and verification agent. **Never claim a feature, build, or test passed without evidence.** Work on a feature branch and submit reviewable PRs; do not overwrite the working version.

## Non-negotiable product requirements

1. Android-only runtime: no VPS needed on the user's phone.
2. Eight-asset TradingView/MT5 design; study the existing source and actual screenshots before implementing any hard-coded navigation.
3. Accessibility-first, event-driven semantic node discovery, bounded UI tree scans, verified state transitions, visual fallback, overlay-independent capture, recovery from stalls/pop-ups, screen-size/orientation adaptation.
4. **Account-type neutrality: NO DEMO-ONLY or REAL-ONLY gates, NO hidden daily/per-user trade quotas, NO arbitrary account or trading-volume locks, NO stealth kill switches.** Repeat this requirement in code review and tests. Do not silently alter user preferences. Broker-imposed constraints, Android permissions, user-configurable risk controls, duplicate-order prevention, and unknown-state protections still apply.
5. Keep all order submissions isolated from the vision/observation layer. Never repeat a trade tap without reconciling the actual MT5 positions/orders state. No unverified screen coordinates for high-impact actions.
6. TradingView automated data use requires the user's claimed authorization to cover the particular use. Do not insert unauthorized bypass, CAPTCHA evasion, credential logging, or privileged Android tricks. Do not claim a legal approval was independently verified.
7. Existing eight symbols in code are BTCUSD, ETHBTC, XAUUSD, USOIL, XAGUSD, EURUSD, USDJPY, GBPUSD. Treat as CURRENT CONFIG, not a permanent hard-coded restriction.
8. Tests before claims: classifier, ad dialog, stale node, rotating/resizing screen, low confidence, freeze, no internet, MT5 unknown state, account type neutrality and no duplicate order.
9. No API-based autonomous trade capability may be claimed when there is only a screenshot. Validate data freshness, spread and symbol mapping separately.

## Phase 1 branch

Feature branch: feature/fusion-x8-accessibility-brain

Implemented as an initial observational skeleton:
- FusionScreenClassifier.kt — Android-independent semantics and two-event stability.
- FusionAccessibilityObserver.kt — bounded main-thread Accessibility event observation, skip unrelated apps and overlays.
- Existing Mt5AccessibilityService.onAccessibilityEvent() hooked to the observer (does NOT change the current trading engine).
- New unit tests and PR CI coverage.

## Your immediate Claude task (P0)

Independent, adversarial review: verify compile/build; find crashes/false positives, stale UI tree, OCR-vs-node mismatch, off-by-one nodes, event storms, TV/MT5 package transitions, panel overlay interference, and regression risk. Report severity, file/line, reproduction, minimal patch and tests. **Repeat no demo/real gating and no hidden trade limits** in every review. Then create a separate PR for fixes, not an unreviewed direct merge.

## Delivery policy

P0 UI observer tests -> P1 state-machine actions with verify-after-act -> P2 window capture/overlay -> P3 8-asset data validation -> P4 broker-safe MT5 execution -> P5 staged device validation.

A passing Gradle test only proves code-level checks, not reliable visual UI navigation or profitable trading. Real-device validation required.
