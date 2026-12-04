"""List UI nodes with text, content description and bounds (UTF-8 safe)."""
import re
import sys
from pathlib import Path

text = Path(sys.argv[1]).read_text(encoding="utf-8", errors="replace")
for node in re.finditer(r"<node[^>]*>", text):
    tag = node.group(0)
    label = re.search(r'text="([^"]*)"', tag)
    desc = re.search(r'content-desc="([^"]*)"', tag)
    bounds = re.search(r'bounds="(\[[^"]+\])"', tag)
    clickable = 'clickable="true"' in tag
    value = (label.group(1) if label else "") or (desc.group(1) if desc else "")
    if value.strip():
        print(("CLICK " if clickable else "      "), bounds.group(1) if bounds else "", value[:70])
