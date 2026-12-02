# Fusion X8 — Android Accessibility Architecture v0.1

Status: development specification, NOT a completed trading robot.

## User policy (must be repeated in every Claude task)

**NO DEMO/REAL account-type restrictions. NO hidden daily quotas, arbitrary account/lot/asset locks or stealth kill switches. NO unilateral user-setting changes.** Preserve broker requirements, user-selected risk settings, Android permissions, order idempotency and unknown-screen safety. Trade counts and cooldowns from existing code must be audited and made explicit/configurable rather than silently imposed.

## Perception and control stack

1. **Accessibility semantic eyes:** react to window state/content/scroll events and read role, package, bounds, text, content description and resource IDs from a bounded foreground application node tree.
2. **Vision fallback:** only when semantic evidence is insufficient; OCR/chart/icon parsing with confidence and freshness timestamps.
3. **World model:** current app, screen, symbol, timeframe, last visible modal, network/quote freshness, confidence, pending action and last verified result.
4. **Planner:** state-machine navigation with exactly one pending action and explicit expected postcondition. Rebuild route if actual screen differs. Do not guess tap positions when UI state is unknown.
5. **Executor + recovery:** semantic click before gesture; verify each transition; reconcile order result in MT5 before retrying after timeout, crash or network loss.

## Screen graph

TradingView: home -> watchlist -> symbol search -> chart -> indicator list -> indicator settings -> chart.

MT5: quotes -> chart -> order ticket -> positions -> chart. History and manual positions are independent verification paths.

Transient states: loading, ad, keyboard, unexpected popup, connectivity loss, background, rotation, inaccessible node tree.

## Stall, ad and overlay rules

- Loading is resolved by event observation and bounded rechecking, not a fixed sleep.
- An ordinary ad must be positively identified before its dismissal is attempted. Never dismiss financial confirmation, permission, CAPTCHA or security dialogs blindly.
- Android API 34+ window screenshot should be tested to capture the target app beneath overlays; keep older safe fallback. Use current window geometry on every transition, not permanent coordinates.
- After orientation/font/display changes, invalidate all geometry and reclassify.
- If app restarts after an order tap, recover pending intent from local journal and reconcile MT5 orders before sending any new action.

## Eight instruments

Current repo defaults: BTCUSD, ETHBTC, XAUUSD, USOIL, XAGUSD, EURUSD, USDJPY, GBPUSD.
Treat these as editable defaults, not a licensing whitelist. For each mapped broker symbol, compare M15 trend, M5 setup, M1 timing, spread, fees, slippage, volatility, quote age, execution status and exposure. Sequential UI scans are not equivalent to concurrent tick streams. Use authorized, fresh structured feeds where required.

## Test contract

- TV and MT5 screen fixtures across supported languages.
- Two consistent observations required; unknown resets confirmation.
- False ad test: generic "Close" must not be interpreted as advertisement.
- 100+ rapid Accessibility events without freezing the main thread.
- Rotation, font scaling, overlay covering controls, internet loss, app crash, stale screenshot.
- Wrong MT5 symbol, unknown order receipt, duplicate tap and manual trades.
- Identical classification for otherwise identical screens labelled Demo or Real.
- No hidden trade quota gate; no read-only observer invoking any trade action.
- User-device validation required after CI. Unit test success does not prove profitable trades.

## Current implementation

Phase P0 has an isolated classifier, a bounded event-driven observer, unit tests, Android manifest and Accessibility configuration, and PR CI. Old OCR polling and existing MT5 trading actions remain unchanged. Full TV automation, eight-asset scanning and final MT5 integration are NOT yet delivered.
