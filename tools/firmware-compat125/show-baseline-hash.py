"""Print the baseline hashes that staging recorded for the given files."""
import json
import sys
from pathlib import Path

stage = Path(sys.argv[1] if len(sys.argv) > 1 else "/var/tmp/uavf-compat125-build-D")
ledger = json.loads((stage / "compat125-stage.json").read_text())
baseline = ledger["baseline_source_files"]
for name in sys.argv[2:]:
    print(name, baseline.get(name))
