# Institutional X release gate — owner direction 2026-11-30

Do not build or distribute intermediate APKs on the institutional research branch. Existing v7.0 branch and execution stay unchanged. Run unit/research tests only. Final APK requires explicit release decision after integrations, data licensing, numerical tests, independent backtests, phone tests and owner review. Never claim that adding indicators alone guarantees returns.

## Integration status
- Ta4j, TA-Lib: dependencies and shadow research; build passed on 33698c3, no device proof.
- FreqAI, LEAN, VectorBT, Optuna, XGBoost, ONNX: not fully integrated. Research tooling to be isolated from Android execution, model parity and promotion checks required.
- External feeds, news, sentiment, liquidity, correlation, verified broker fills and realistic basket-exit research: not complete.
- No untested model may change production execution; no silent changes to TP/SL, lot or current strategy modes.
- All release gates must be evidenced; no generated artifact alone constitutes a release.
