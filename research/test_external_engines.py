import json
import pytest
from research_lab import smoke_data
from external_engines import prepare_freqai,prepare_lean

def test_freqai_config_and_local_history(tmp_path):
    raw=smoke_data(2304)
    span=prepare_freqai(raw,tmp_path,"BTC/USDT",True)
    assert span=="20200105-20200109"
    cfg=json.loads((tmp_path/"config.json").read_text())
    assert cfg["dry_run"] is True
    assert cfg["exchange"]["key"]==""
    assert cfg["freqai"]["data_split_parameters"]["shuffle"] is False
    assert len(json.loads((tmp_path/"data/BTC_USDT-5m.json").read_text()))==2304
    with pytest.raises(ValueError):prepare_freqai(raw,tmp_path,"EUR/USD",True)
    with pytest.raises(ValueError):prepare_freqai(raw,tmp_path,"BTC/USDT",False)

def test_lean_file_partition(tmp_path):
    params=prepare_lean(smoke_data(2304),tmp_path,5.0)
    assert params=={"start":"20200101","end":"20200108","cost-bps":"5.0"}
    files=sorted(tmp_path.glob("*.csv"))
    assert len(files)==8
    assert len(files[0].read_text().splitlines())==289
