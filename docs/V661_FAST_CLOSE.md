# 6.6.1 Fast Close
- Exact visible MT5 close-all accessibility action can be submitted during the verified close transaction without waiting for OCR. No guessed fast-path coordinate, unchanged thresholds.
- Busy scan scheduling 400ms -> 40ms; Android screenshot rate limits, OCR and broker latency still apply. Trade/close scans skip six chart-specific crops. Chart entry still needs the regular scan.
- Distinguish used margin from free margin in close verification; retain navigation intent after a close request while remaining in MT5. Verify return on a subsequent chart frame. User STOP and settings remain respected.
- Measured close trigger-to-request latency is diagnostic only, not broker fill latency. Physical demo acceptance still required; tenfold end-to-end improvement is not established.
