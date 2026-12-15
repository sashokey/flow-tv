from pathlib import Path
import os
import shutil
import sys
import tempfile
import zipfile

from inputs import LOCK, check, inspect_zip, unpack

WHEELS = ("mypy", "mypy_extensions", "typing_extensions", "pathspec", "librt", "ast_serialize")


def install(files: dict[str, Path], tools: Path) -> None:
    for name in ("shellcheck", "staticcheck"):
        with tempfile.TemporaryDirectory(dir=tools) as folder:
            source = Path(folder) / name
            unpack(files[name], source)
            shutil.copyfile(source / name, tools / "bin" / name)
    inspect_zip(files["glslang"])
    with zipfile.ZipFile(files["glslang"]) as package:
        (tools / "bin/glslang").write_bytes(package.read("bin/glslang"))
    for name in ("shellcheck", "staticcheck", "glslang"):
        path = tools / "bin" / name
        check(path, LOCK["analyzers"][name])
        path.chmod(0o755)
    for name in WHEELS:
        inspect_zip(files[name])
        with zipfile.ZipFile(files[name]) as wheel:
            wheel.extractall(tools / "mypy")


def verify(out: Path) -> None:
    tools = out / "tools"
    for name, digest in LOCK["analyzers"].items():
        check(tools / "bin" / name, digest)
    cache = Path(os.environ.get("FLOW_CACHE", out / "archives"))
    folder = tools / "mypy"
    expected: set[Path] = set()
    for name in WHEELS:
        item = LOCK["archives"][name]
        wheel = cache / item["file"]
        check(wheel, item["sha256"])
        with zipfile.ZipFile(wheel) as package:
            for entry in package.infolist():
                if entry.is_dir():
                    continue
                path = folder / entry.filename
                expected.add(path)
                if path.is_symlink() or path.read_bytes() != package.read(entry):
                    raise ValueError(entry.filename)
    if {p for p in folder.rglob("*") if not p.is_dir() or p.is_symlink()} != expected:
        raise ValueError("mypy inventory")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
