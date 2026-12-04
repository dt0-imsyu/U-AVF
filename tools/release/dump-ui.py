"""List visible UI text and bounds from a uiautomator dump."""
import re
import sys
from pathlib import Path

text = Path(sys.argv[1]).read_text(encoding="utf-8", errors="replace")
pattern = re.compile(r'text="([^"]*)"[^>]*bounds="(\[[^"]+\])"')
for match in pattern.finditer(text):
    label = match.group(1).strip()
    if label:
        print(match.group(2), label[:80])
