from pathlib import Path
import os
import shutil
import sys
import tarfile
import tempfile
import zipfile

from inputs import LOCK, ROOT, check, inspect_zip, safe_member, unpack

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


def verify_toolchain(out: Path) -> None:
    tools = out / "tools"
    for relative, expected in LOCK["nativeFiles"].items():
        tool = tools / relative
        target = tool.resolve()
        if not target.is_relative_to(tools.resolve()):
            raise ValueError(relative)
        check(target, expected)
        if tool.parent.name == "bin":
            selected = shutil.which(tool.name)
            if not selected or Path(selected).resolve() != target:
                raise ValueError(tool.name)
    for name in ("RUSTC", "RUSTC_WRAPPER", "RUSTC_WORKSPACE_WRAPPER", "CARGO_BUILD_RUSTC",
                 "CARGO_BUILD_RUSTC_WRAPPER", "CARGO_BUILD_RUSTC_WORKSPACE_WRAPPER"):
        if os.environ.get(name):
            raise ValueError(name)


def verify_crate(archive: Path, source: Path) -> None:
    check(archive, LOCK["crates"][archive.name])
    expected = {source / ".cargo-ok"}
    with tarfile.open(archive) as package:
        for entry in package:
            if entry.isdir():
                continue
            relative = Path(entry.name)
            safe_member(relative)
            if not entry.isfile() or relative.parts[0] != source.name:
                raise ValueError(entry.name)
            path = source.parent / relative
            content = package.extractfile(entry)
            if content is None or path.is_symlink() or path.read_bytes() != content.read():
                raise ValueError(entry.name)
            expected.add(path)
    if {p for p in source.rglob("*") if p.is_symlink() or not p.is_dir()} != expected:
        raise ValueError(source.name)


def verify_crates(out: Path) -> None:
    registry = out / "cargo/registry"
    archives = sorted(registry.glob("cache/*/*.crate"))
    if [p.name for p in archives] != sorted(LOCK["crates"]):
        raise ValueError("Cargo registry inventory")
    for archive in archives:
        verify_crate(archive, registry / "src" / archive.parent.name / archive.stem)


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
    elif sys.argv[2:] == ["toolchain"]:
        verify_toolchain(output)
    elif sys.argv[2:] == ["crates"]:
        verify_crates(output)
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
