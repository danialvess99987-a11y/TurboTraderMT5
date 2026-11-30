# Professional rebuild — Vision QA, stage 1

This branch is intentionally read-only: no automated order submission, closing or symbol navigation is authorized. It is not a trading release.

## Acceptance gates
- Screen QA on actual POCO C65: MT5 chart, dropdown, trade, history, notification shade, app switch, overlay covering header, red/blue prices, decimal superscripts, localization and rotation. Compare symbol, timeframe, bid, ask and lot against the same captured frame. Record misses, false positives and latency. No stale signal may be displayed.
- Market QA: distinguish broker quote from external futures/spot references; timestamp validation, closed M5 bars, gaps, warm-up, stale feed, no synthetic volume. Score is not win probability.
- Execution QA: verify demo account identity immediately before every action; use per-order confirmation, position ownership, broker-native protective orders and stop on ambiguity; never bulk-close unrelated positions.
- Strategy QA: independent backtest with spread, slippage, commissions and out-of-sample data; paper trading, then demo integration tests. Do not claim profitability from compilation.
- Release: passing unit tests, screen fixture/instrumented tests, device demo evidence, signed release APK and documented limitations. Until those gates pass, keep automated execution disabled.

No personal VPS required at runtime; public feeds have independent availability and licensing constraints.

## 5.5 integration
Automatic navigation has been restored independently of order permission. The original order and close routes are reachable only with visible active Exness demo-account evidence. Existing user controls are retained. The old bulk-close and burst submission implementation is not production qualified; native SL/TP and broker order verification remain unresolved. No real-account readiness is claimed. Device tests are still required.

## 5.6 basket and screen regression fixes
Basket TP/SL use configured batch size, not observed number of open positions. Exact group action label, priority for explicit page evidence, account header P/L instead of a partial visible sum. Automatic close-all remains limited to verified demo account and enabled auto-close; user explicitly requested all positions including manually opened demo positions. The UI flow is not a guaranteed stop-loss; no real-account readiness, realized-P/L confirmation or profitability claim. On-device testing is still required.

## 5.7 account-neutral configuration
At the owner's explicit request, demo-account gating is removed. START/STOP, auto-close and configured position size limits remain unchanged. A dedicated bottom P/L OCR crop and signed/colored amount validation trigger account-wide Trade header verification before group close. Close-all can include manually opened positions and on a live account has financial consequences. Unit tests only validate parsing and thresholds; actual execution, fill confirmation and broker-native protections are not qualified. No guaranteed loss cap or profitability. Previous demo-only descriptions refer to earlier builds.
