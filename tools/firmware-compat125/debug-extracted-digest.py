#!/usr/bin/env python3
"""Compare an exported submodule directory to its recorded archive digest."""
import importlib.util
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("stage", ROOT / "tools/firmware-compat125/stage.py")
stage = importlib.util.module_from_spec(spec)
spec.loader.exec_module(stage)

target = Path(sys.argv[1])
print("exists:", target.is_dir())
print("digest:", stage.submodule_tree_digest(target))
