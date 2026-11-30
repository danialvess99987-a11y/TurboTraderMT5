# No paid API requirement
Owner direction: no paid API keys or mandatory subscriptions. Do not purchase or register services on behalf of owner. Existing paid-capable adapters may remain optional, never required by release. No scraping or circumventing provider restrictions.
- Binance public market data: crypto reference only, keyless; depth adapter in free_sources.py. BTCUSDT is not broker BTCUSD; do not treat it as identical.
- Federal Reserve official RSS: release headlines and timestamps; not a comprehensive calendar or a price feed.
- ECB official SDMX API: daily macro/reference exchange rates, not M5 signals.
- Dukascopy free historical CSV export: candidate for offline tests, subject to permitted usage and symbol coverage.
- For actual MT5 prices and costs prefer user-authorized broker terminal observations/export. Need real broker history, verified fills and device checks. No assumption of free live tick coverage for all eight assets. Do not silently fabricate missing data.
- TradingView/Investing.com remain manual unless permitted programmatic access is verified. Twelve Data/Trading Economics not mandatory.
Links: https://github.com/binance/binance-spot-api-docs/blob/master/faqs/market_data_only.md ; https://www.federalreserve.gov/feeds/feeds.htm ; https://data.ecb.europa.eu/help/api/data ; https://www.dukascopy.com/swiss/english/marketwatch/historical/
No intermediate APKs; existing stable branch remains untouched.
