"""Write a UTF-8 UI listing from a uiautomator dump (console-safe)."""
import re
import sys
from pathlib import Path

source, target = Path(sys.argv[1]), Path(sys.argv[2])
text = source.read_text(encoding="utf-8", errors="replace")
rows = []
for node in re.finditer(r"<node[^>]*>", text):
    tag = node.group(0)
    label = re.search(r'text="([^"]*)"', tag)
    desc = re.search(r'content-desc="([^"]*)"', tag)
    bounds = re.search(r'bounds="(\[[^"]+\])"', tag)
    value = (label.group(1) if label else "") or (desc.group(1) if desc else "")
    if value.strip():
        click = "CLICK" if 'clickable="true"' in tag else "     "
        rows.append(f"{click} {bounds.group(1) if bounds else ''} :: {value}")
target.write_text("\n".join(rows) + "\n", encoding="utf-8")
print("WROTE", len(rows))
