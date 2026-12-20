from pathlib import Path
import sys

from inputs import ROOT, LOCK, check, engine_source
from rust_checks import reviewed_lines
from shaders import compile_shader


def verify_inputs(base: Path) -> None:
    for folder in ("opensvpflow", "patches"):
        files = {folder + "/" + p.name for p in (ROOT / folder).iterdir() if p.name != "__pycache__"}
        if files != {p for p in LOCK["patchTools"] if p.startswith(folder + "/")}:
            raise ValueError("unexpected patch files")
    for path, digest in LOCK["patchTools"].items():
        check(ROOT / path, digest)
    if (base / "gles.rs").exists():
        raise ValueError("already transformed")
    for name, digest in LOCK["inputs"].items():
        check(base.parents[2] / engine_source(name), digest)


def verify_generated(base: Path, stock: Path) -> None:
    check(Path("dispatch"), LOCK["patchOutputs"]["dispatch"])
    for name, digest in LOCK["generated"].items():
        check(Path(name) if name == "flow_shader.h" else base.parents[2] / engine_source(name), digest)
    reviewed_lines(stock, base)


def verify_shaders(out: Path) -> None:
    header = out / "port/flow_shader.h"
    check(header, LOCK["generated"]["flow_shader.h"])
    compile_shader(out, header)
    compile_shader(out, header, assess=True)


def verify_release(out: Path) -> None:
    for name, digest in LOCK["release"].items():
        check(out / name, digest)
        compile_shader(out, out / name)
        check(out / name, digest)


match sys.argv[1:]:
    case ["inputs", folder]:
        verify_inputs(Path(folder))
    case ["generated", folder, original]:
        verify_generated(Path(folder), Path(original))
    case ["shaders", folder]:
        verify_shaders(Path(folder))
    case ["release", folder]:
        verify_release(Path(folder))
    case _:
        sys.exit("Invalid verification mode")
