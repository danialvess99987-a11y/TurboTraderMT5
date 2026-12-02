# Claude Code — TurboTrader Fusion X8 / Android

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
