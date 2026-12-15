import hashlib
import os
from pathlib import Path
import subprocess
import sys

import inputs as archive_tools


ROOT = Path(__file__).resolve().parents[1]
MODULE = Path("crates/svpflow2/src")


def reference_files(original: Path, dispatch: Path) -> dict[str, bytes]:
    files = {path.relative_to(original).as_posix(): path.read_bytes()
             for path in (original / "crates").rglob("*") if path.is_file()}
    files["dispatch"] = dispatch.read_bytes()
    return files


def inputs(original: Path) -> dict[str, bytes]:
    return reference_files(original, original.parents[1] / "port/dispatch")


def record(root: Path, lock: archive_tools.Lock, name: str, script: bytes, resolved: bytes, output: bytes) -> None:
    if name not in lock["editor"]["editable"]:
        raise ValueError(f"Only the svpflow2 GLES port is editable: {name}")
    file = Path(name).name
    path = f"patches/{file}.sed"
    (root / path).write_bytes(script)
    lock["patchTools"][path] = hashlib.sha256(script).hexdigest()
    lock["resolved_patches"][file] = hashlib.sha256(resolved).hexdigest()
    lock["generated"][file] = hashlib.sha256(output).hexdigest()


def replay(root: Path, lock: archive_tools.Lock, archive: Path, base: Path) -> tuple[Path, Path]:
    base.mkdir()
    original = base / "src/osvp"
    original.parent.mkdir()
    archive_tools.unpack(archive, original)
    output = base / "port"
    env = dict(os.environ, PATH=str(Path(sys.executable).parent) + os.pathsep + os.environ["PATH"])
    subprocess.run(["bash", root / "scripts/transform.sh", original, output], env=env, check=True)
    subprocess.run([sys.executable, "-B", "-Werror", root / "opensvpflow/render.py", base], check=True)
    for name, expected in lock["release"].items():
        archive_tools.check(base / name, expected)
    return original, output / "engine"


def apply(original: Path, lock: archive_tools.Lock) -> None:
    sys.path.insert(0, str(ROOT))
    from patches import digest, expand, require
    dispatch = Path("dispatch")
    archive_tools.check(dispatch, lock["patchOutputs"]["dispatch"])
    files = reference_files(original, dispatch)
    targets = lock["editor"]["editable"]
    if {str(MODULE / name) for name in lock["resolved_patches"]} != set(targets):
        raise ValueError("Invalid patch targets")
    for name in targets:
        require(Path(name).parent == MODULE and name.endswith(".rs"), f"Invalid target: {name}")
        file = Path(name).name
        script = expand((ROOT / "patches" / (file + ".sed")).read_bytes(), files)
        require(digest(script) == lock["resolved_patches"][file], f"Invalid resolved patch: {file}")
        patch = Path(file + ".sed")
        patch.write_bytes(script)
        output = subprocess.check_output(["/usr/bin/sed", "-E", "-f", patch],
                                         input=files.get(name, b"\n"), env={"LC_ALL": "C"}, timeout=30)
        (Path("engine") / name).write_bytes(output)


if __name__ == "__main__":
    apply(Path(sys.argv[1]), archive_tools.LOCK)
