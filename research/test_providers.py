import pytest
from datetime import datetime,timezone
from providers import parse_twelve,parse_calendar,ProviderError

def test_closed_bars_and_identity():
    body={"meta":{"symbol":"EUR/USD","interval":"5min"},"values":[
        {"datetime":"2026-01-01 00:05:00","open":"1","high":"2","low":"1","close":"1.5"},
        {"datetime":"2026-01-01 00:00:00","open":"1","high":"2","low":"1","close":"1.5"}]}
    now=datetime(2026,1,1,0,7,tzinfo=timezone.utc)
    assert len(parse_twelve(body,"EUR/USD","5min",now))==1
    with pytest.raises(ProviderError):parse_twelve(body,"GBP/USD","5min",now)

def test_error_and_calendar():
    with pytest.raises(ProviderError):parse_calendar({"error":"unauthorized"})
    assert len(parse_calendar([{"Date":"2026-01-01T00:00:00","Importance":3,"Event":"CPI","Country":"United States","CalendarId":"1"}]))==1
