from pathlib import Path
import sys

from inputs import ROOT, LOCK, check

mode, folder = sys.argv[1:]
base = Path(folder)
if mode == "inputs":
    for folder in ("opensvpflow", "patches"):
        files = {folder + "/" + p.name for p in (ROOT / folder).iterdir() if p.name != "__pycache__"}
        if files != {p for p in LOCK["patchTools"] if p.startswith(folder + "/")}:
            raise ValueError("unexpected patch files")
    for path, digest in LOCK["patchTools"].items():
        check(ROOT / path, digest)
    if (base / "gles.rs").exists():
        raise ValueError("already transformed")
if mode == "generated":
    check(Path("dispatch"), LOCK["patchOutputs"]["dispatch"])
for name, expected in LOCK[mode].items():
    check(Path(name) if name == "flow_shader.h" else base / name, expected)
