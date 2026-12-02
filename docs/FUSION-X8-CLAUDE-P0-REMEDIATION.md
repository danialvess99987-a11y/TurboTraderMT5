# Fusion X8 — Claude P0 audit remediation (2026-12-02)

This is **code review scope**, not proof of end-to-end autonomous trading or device compatibility.

## Owner constraints, repeated for each Claude task

1. TradingView scanning **ONLY** via OANDA-origin symbols. If the provider is off-screen, unreadable or unavailable, it MUST NOT fall back to ICE, FOREXCOM, Vantage or another source.
2. MT5 execution may use a separately mapped broker instrument; its live bid/ask and order constraints come from the actual MT5 broker, never assumed from OANDA.
3. No hidden account-type demo/real locks, covert daily trade quotas, arbitrary lot/count limits, stealth cooldowns, or unilateral user-setting changes.
4. Broker rules, explicit user risk limits, UI-state verification, quote freshness and duplicate-order protection are **correctness checks**, not secret trade restrictions.
5. Do not touch the current working \`main\` branch or start live trading while the tests are incomplete.

## Exact fixes in draft PR #20

- **P0-1**: Added distinct statuses \`NOT_IN_VISIBLE_RESULTS\`, \`PROBE_FAILED\`, and \`OANDA_MISSING\` (only when list exhaustion is proven). Android probe failures are not misreported as vendor unavailability. Below-fold OANDA is not absent.
- **P0-2, partial**: Only a clickable **result row** is actionable; the \`+\` child is never substituted. **No actual row clicking action is enabled**. Device-specific exact node handle, second probe, and UI transition verification remain outstanding.
- **P0-3, model-level only**: OANDA source proof requires observed provider and symbol labels and unique frame/window ID; scan indicator frame, UI frame and source proof ID must match. A real same-header observation collector is **not yet implemented**, so runtime provenance is not fully proven.
- **P0-4**: Explicitly clipped candles request TV/MT5 scale restoration, even if image bounds fall outside plot; \`realtimeEdgeVisible\` is required for \`READY\`. A historical view returns pan plan, unknown current edge returns WAIT.
- **P0-5**: An \`Auto scale\` toggle is selectable only if checkable and verified OFF, with no trade/order context; same calibration cannot trigger the toggle twice.
- **P0-6**: Calibration is bound to app + base symbol + timeframe + observed OANDA source; a new screenshot must be at least 150 ms after the dispatched adjustment; changed chart identity aborts.
- **P0-7**: Broker quotes must have finite positive bid, ask >= bid, valid nonnegative price-unit execution costs, future/stale quote rejection, recent indicator timestamps and unambiguous instrument mapping. Zero spread is allowed (no fabricated restriction).

## Device/engineering gates still open

- Capture real TradingView chart source labels from the SAME current chart header and window+frame as indicator pixels; force source proof only from this collector.
- Discover/scroll OANDA search results, ensure row itself uniquely clickable (never \`+\`), re-probe immediately before navigating and confirm \`OANDA:SYMBOL\` after opening.
- Implement actual window screenshot candle detector and current realtime-edge evidence. The present math assumes externally obtained measurements and makes no device behavior claim.
- Resolve/chart-control zone from actual Accessibility structural hierarchy, not untrusted metadata.
- Integrate safe navigation executor and scanner with TV/MT5 UI; chart Auto toggle path must have real checkbox state.
- Build restart-safe MT5 order ledger, verify confirmed broker ticket independently; remove forced X3/timed cooldown in legacy engine under owner's explicit setting rules.
- POCO C65 Android 15 real-device tests: phone orientation, OANDA symbol availability across 8 assets, broker suffix, popup/IME, overlay, symbol switching, app restart and order reconciliation.

## Quality gate

- All P0 tests and Android build must pass.
- Claude's independent **re-review** must be inspected and unresolved high-severity findings fixed in another reviewable branch before any merge.
- Passing JVM tests is not an executable 8-asset Android scanner or license to trade.
