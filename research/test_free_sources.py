import pytest
from free_sources import parse_fed_rss,crypto_depth
from providers import ProviderError

def test_feed():
    b=b'<rss><channel><item><title>Policy release</title><pubDate>Mon, 30 Nov 2026 15:00:00 GMT</pubDate><link>https://www.federalreserve.gov/</link></item></channel></rss>'
    result=parse_fed_rss(b)
    assert len(result)==1 and result[0]["source"]=="Federal Reserve"
    assert result[0]["published_utc"]=="2026-11-30T15:00:00+00:00"

def test_unsafe_xml_and_unsupported_asset():
    with pytest.raises(ProviderError):parse_fed_rss(b'<!DOCTYPE rss><rss/>')
    with pytest.raises(ValueError):crypto_depth("XAUUSD")
