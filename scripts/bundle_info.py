from localize import read_catalog
from validation import plist, text
from pathlib import Path
import plistlib
import sys

source = Path(__file__).resolve().parents[1]
english = read_catalog(source / "locales/en.json")
template = plist(Path(sys.argv[1]).read_bytes())
if not isinstance(template.get("CFBundleDisplayName"), str):
    raise ValueError("CFBundleDisplayName")
for name, value in template.items():
    if isinstance(value, str) and value.startswith("{{"):
        template[name] = text(english[value[2:-2]])
Path(sys.argv[2]).write_bytes(plistlib.dumps(template, fmt=plistlib.FMT_BINARY))
