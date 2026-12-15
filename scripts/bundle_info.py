import json
from pathlib import Path
import plistlib
import sys

source = Path(__file__).resolve().parents[1]
english = json.loads((source / "locales/en.json").read_bytes())
template = plistlib.loads(Path(sys.argv[1]).read_bytes())
for name, value in template.items():
    if isinstance(value, str) and value.startswith("{{"):
        template[name] = english[value[2:-2]]
Path(sys.argv[2]).write_bytes(plistlib.dumps(template, fmt=plistlib.FMT_BINARY))
