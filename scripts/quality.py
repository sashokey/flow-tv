from pathlib import Path
import os
import shutil
import sys
import tempfile
import zipfile

from inputs import LOCK, ROOT, check, inspect_zip, unpack

WHEELS = ("mypy", "mypy_extensions", "typing_extensions", "pathspec", "librt", "ast_serialize")


def install(files: dict[str, Path], tools: Path) -> None:
    for name in ("shellcheck", "staticcheck", "golangci-lint"):
        with tempfile.TemporaryDirectory(dir=tools) as folder:
            source = Path(folder) / name
            unpack(files[name], source)
            shutil.copyfile(source / name, tools / "bin" / name)
    inspect_zip(files["glslang"])
    with zipfile.ZipFile(files["glslang"]) as package:
        (tools / "bin/glslang").write_bytes(package.read("bin/glslang"))
    for name in ("shellcheck", "staticcheck", "golangci-lint", "glslang"):
        path = tools / "bin" / name
        check(path, LOCK["analyzers"][name])
        path.chmod(0o755)
    for name in WHEELS:
        inspect_zip(files[name])
        with zipfile.ZipFile(files[name]) as wheel:
            wheel.extractall(tools / "mypy")


def verify_java(cache: Path) -> str:
    for path in ("scripts/java-check.sh", "scripts/android.astub"):
        check(Path(path), LOCK["patchTools"][path])
    version = LOCK["tools"]["checker"]
    for name in ("checker", "checker-util", "checker-qual", "checker-qual-android"):
        item = LOCK["archives"][name]
        filename = f"{name}-{version}.jar"
        if item["file"] != filename:
            raise ValueError(filename)
        check(cache / filename, item["sha256"])
    return version


def verify_go(out: Path) -> None:
    for path in ("scripts/golangci.yml", "scripts/go-check.sh",
                 "mac/cmd/checktypes/main.go", "mac/cmd/checktypes/inferred.go"):
        check(Path(path), LOCK["goChecks"][path])
    for name in ("golangci-lint", "staticcheck"):
        check(out / "tools/bin" / name, LOCK["analyzers"][name])


def verify(out: Path) -> None:
    for script in ("scripts/python-check.sh", "scripts/python_policy.py", "scripts/lint.sh"):
        check(Path(script), LOCK["patchTools"][script])
    tools = out / "tools"
    for name, digest in LOCK["analyzers"].items():
        check(tools / "bin" / name, digest)
    cache = Path(os.environ.get("FLOW_CACHE", out / "archives"))
    verify_java(cache)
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
    output = Path(sys.argv[1])
    if sys.argv[2:] == ["resolve"]:
        print(output.resolve())
    elif sys.argv[2:] == ["native"]:
        script = "scripts/native-warnings.sh"
        check(ROOT / script, LOCK["patchTools"][script])
    elif sys.argv[2:] == ["jni"]:
        header = output / "local_flowtv_player_Player.h"
        check(header, LOCK["jni"])
        if set(output.iterdir()) != {header}:
            raise ValueError("unexpected JNI headers")
        print(header)
    elif sys.argv[2:] == ["go"]:
        verify_go(output)
    elif sys.argv[2:] == ["java"]:
        print(verify_java(Path(os.environ.get("FLOW_CACHE", output / "archives"))))
    else:
        verify(output)
