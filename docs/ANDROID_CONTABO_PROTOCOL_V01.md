# TurboTrader Android ↔ Contabo protocol v0.1 (draft)

Status: design contract only; no server deployment or Android client integration yet.

## Trust boundary
The server computes market assessments; Android validates current MT5 symbol, account state, signal freshness and local execution state before any action. A signal is never an unconditional order command.

## Message envelope (JSON over TLS)
Required: `version` (1), `message_id` (UUID), `created_at_ms` (UTC epoch), `expires_at_ms`, `device_id` (opaque identifier), `kind`, `payload`. Reject unknown versions, expired messages, missing fields and duplicate message IDs. Never transmit broker passwords.

Kinds:
- `heartbeat`: device/app version, connection state, server time; no trading action.
- `market_snapshot`: symbol, timeframe, candle close timestamp, bid/ask, source and observation time.
- `signal_proposal`: symbol, timeframe, side (buy/sell/none), confidence, rationale, source candle timestamp and expiry; informational until locally validated.
- `execution_receipt`: proposal ID, local decision, observed broker result and error code; never assume success on timeout.
- `risk_state`: observed open positions, floating P&L, configured limits and freshness.

## Operational constraints
- TLS, per-device authentication, key rotation, replay protection and audit logs.
- Server reconnect with exponential backoff; bounded queue and no stale command replay.
- Clock-skew checks; no proposal execution without fresh local market/symbol verification.
- Never execute based on OCR alone when target symbol or screen classification is uncertain.
- Idempotency key per proposed trade; explicit reconciliation after network timeouts.
- No arbitrary account-type license gates. Broker authorization and user-configured risk checks remain.
- Real-money automated execution is not activated by this protocol draft.

## Next proof points
1. Stand up authenticated read-only heartbeat endpoint on Contabo.
2. Test Android heartbeat request/response and reconnect without placing orders.
3. Run simulated signal proposals and duplicate/stale rejection tests.
4. Only after these pass, integrate with the existing strategy and execution engine.
