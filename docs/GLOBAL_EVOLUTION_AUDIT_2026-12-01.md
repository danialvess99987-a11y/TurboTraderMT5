# TurboTrader evolution — baseline audit (2026-12-01)

## Non-destructive scope
- Preserve the existing Android app, package identity, UI, MT5 accessibility behavior and user settings.
- Do not merge into main, deploy to the phone/server, or enable live trading during this audit.
- Compare current main against existing pro/* branches before selecting implementation changes.
- Do not silently add demo/real account feature gates. Keep trade execution protections explicit and testable.

## Verified baseline
- Repository: danialvess99987-a11y/TurboTraderMT5; default branch main.
- Recent commit a2377ca5ae28c84766fa579e5831ea625daefd5b modifies Mt5AccessibilityService.kt (window-root selection and dropdown/symbol detection).
- Other observed changes include TurboEngine.kt; functionality has NOT yet been validated on a device.
- Separate working branch: pro/global-evolution-audit-20261201.

## Audit acceptance checks
1. Chart, symbol dropdown, trade, history, and floating overlay recognized across light/dark themes.
2. Eight configured symbols: detection, selection, switching, and correct order-symbol verification.
3. Candlestick capture: coordinate calibration, scaling, timeframe and stale-frame detection.
4. Trade close: manual positions, profit/loss thresholds, idempotency, return to chart.
5. Signal/review path: bounded latency, stale-response handling, clear failure states.
6. Android lifecycle: accessibility reconnect, screen rotation, app background/foreground.
7. Server channel: authenticated encrypted transport, reconnect/backoff, sequence IDs, duplicate-command rejection, and no execution on stale signals.
8. Strategy testing: out-of-sample walk-forward, spread, commission, slippage, latency, drawdown, and paper/demo forward tests.
9. Regression tests and reproducible APK build before any release.

## Integration checkpoints
- Confirm Contabo server and runner are actually online (repository access does not prove server access).
- Verify Claude CLI authentication and task completion before claiming joint execution.
- Keep broker permissions and actual order placement separate from data and strategy evaluation.

## First milestone
Produce a version-by-version capability matrix and prioritized defects with evidence. Only then implement changes on this branch and run tests.
