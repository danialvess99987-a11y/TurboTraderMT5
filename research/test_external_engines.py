from research_lab import smoke_data
from external_engines import prepare_lean

def test_lean_file_partition(tmp_path):
    params=prepare_lean(smoke_data(2304),tmp_path,5.0)
    assert params=={"start":"20200101","end":"20200108","cost-bps":"5.0"}
    files=sorted(tmp_path.glob("*.csv"))
    assert len(files)==8
    assert len(files[0].read_text().splitlines())==289
