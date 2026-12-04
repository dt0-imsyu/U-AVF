"""Run checked, sequential tests against demo emulators only; never production."""
import os
from pathlib import Path
import subprocess
import sys

if os.environ.get('FIRESTORE_EMULATOR_HOST') not in ('127.0.0.1:18085', 'localhost:18085'):
    raise SystemExit('Start the local demo-uavf Firestore/Auth emulator suite first')
root = Path(__file__).resolve().parent
for name in ('test-v3-rules.py', 'test-migration-emulator.py'):
    subprocess.run([sys.executable, '-B', str(root / name)], check=True)
