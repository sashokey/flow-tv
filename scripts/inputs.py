from pathlib import Path
import hashlib
import json
import os
import shutil
import stat
import subprocess
import tarfile
import sys
import tempfile
import zipfile

from typing import NotRequired, TypedDict


class Archive(TypedDict):
    file: str
    url: str
    sha256: str


class Editor(TypedDict):
    project: str
    commit: str
    support: list[str]
    editable: list[str]


class Lock(TypedDict):
    editor: Editor
    archives: dict[str, Archive]
    archiveLinks: dict[str, dict[str, str]]
    archive: NotRequired[Archive]
    commit: NotRequired[str]
    sources: list[str]
    tools: dict[str, str]
    toolHashes: dict[str, str]
    hostFiles: dict[str, str]
    javaFiles: dict[str, str]
    unsafeReviews: dict[str, dict[str, str]]
    analyzers: dict[str, str]
    goChecks: dict[str, str]
    inputs: dict[str, str]
    generated: dict[str, str]
    materials: dict[str, str]
    patchOutputs: dict[str, str]
    patchTools: dict[str, str]
    resolved_patches: dict[str, str]
    release: dict[str, str]
    cargo: str
    crates: dict[str, str]


ROOT = Path(__file__).resolve().parents[1]
LOCK: Lock = json.loads((ROOT / "dependencies.lock").read_bytes())


def check(file: Path, expected: str) -> None:
    if file.is_symlink() or not file.is_file():
        raise ValueError(file.name)
    checksum = hashlib.sha256()
    with file.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(chunk)
    actual = checksum.hexdigest()
    if actual != expected:
        raise ValueError((file.name, actual))


def archive(cache: Path, item: Archive) -> Path:
    target = cache / item["file"]
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=cache) as tmp:
            part = Path(tmp) / "download"
            subprocess.run(["curl", "-qfsSL", "--proto", "=https", "--retry", "3",
                            item["url"], "-o", part], check=True)
            check(part, item["sha256"])
            part.replace(target)
    check(target, item["sha256"])
    return target


def safe_member(path: Path) -> None:
    if path.is_absolute() or ".." in path.parts or not path.parts:
        raise ValueError(str(path))


def validate_links(src: Path, links: dict[str, str], members: set[Path]) -> None:
    if links != LOCK["archiveLinks"].get(src.name, {}):
        raise ValueError(src.name)
    for name, target in links.items():
        dest = Path(os.path.normpath(Path(name).parent / target))
        safe_member(dest)
        if any(Path(name) in item.parents for item in members):
            raise ValueError(name)


def inspect_tar(src: Path) -> None:
    links, paths, roots = {}, set(), set()
    with tarfile.open(src) as archive:
        for entry in archive:
            path = Path(entry.name)
            safe_member(path)
            roots.add(path.parts[0])
            stripped = Path(*path.parts[1:])
            if entry.isdir():
                continue
            if len(path.parts) < 2 or stripped in paths:
                raise ValueError(entry.name)
            paths.add(stripped)
            if entry.issym():
                links[str(stripped)] = entry.linkname
            elif not entry.isfile():
                raise ValueError(entry.name)
    if len(roots) != 1:
        raise ValueError(src.name)
    validate_links(src, links, paths)


def inspect_zip(src: Path) -> None:
    links, paths = {}, set()
    with zipfile.ZipFile(src) as archive:
        for entry in archive.infolist():
            path = Path(entry.filename)
            safe_member(path)
            if path in paths:
                raise ValueError(entry.filename)
            paths.add(path)
            if stat.S_ISLNK(entry.external_attr >> 16):
                links[entry.filename] = archive.read(entry).decode()
    validate_links(src, links, paths)


def unzip(src: Path, dest: Path) -> None:
    inspect_zip(src)
    subprocess.run(["/usr/bin/unzip", "-q", src, "-d", dest], check=True)


def unpack(src: Path, dest: Path) -> None:
    inspect_tar(src)
    dest.mkdir(parents=True)
    subprocess.run(["/usr/bin/tar", "-xf", src, "--strip-components=1", "-C", dest], check=True)


def provision(files: dict[str, Path], tools: Path) -> None:
    tools.mkdir()
    unzip(files["ndk"], tools)
    for name in ["rustc", "cargo", "rust-std", "rust-std-arm", "clippy"]:
        with tempfile.TemporaryDirectory(dir=tools) as tmp:
            installer = Path(tmp) / name
            unpack(files[name], installer)
            subprocess.run(["bash", "install.sh", "--disable-ldconfig", "--prefix=" + str(tools)],
                           cwd=installer, check=True)
    for name in ["jinja2", "markupsafe", "meson"]:
        inspect_zip(files[name])
        with zipfile.ZipFile(files[name]) as wheel:
            wheel.extractall(tools / "python")
    inspect_zip(files["ninja"])
    with zipfile.ZipFile(files["ninja"]) as wheel:
        binary, = [item for item in wheel.namelist() if item.endswith("/scripts/ninja")]
        ninja = tools / "bin/ninja"
        ninja.write_bytes(wheel.read(binary))
        ninja.chmod(0o755)
    launcher = tools / "bin/meson"
    launcher.write_text('#!/bin/sh\nexec python3 -B -Werror -m mesonbuild.mesonmain "$@"\n')
    launcher.chmod(0o755)


def main(out: Path) -> None:
    if out == ROOT or ROOT in out.parents:
        raise ValueError("out")
    cache = Path(os.environ.get("FLOW_CACHE", out / "archives")).resolve()
    cache.mkdir(parents=True, exist_ok=True)
    files = {name: archive(cache, row) for name, row in LOCK["archives"].items()}
    for name in LOCK["sources"]:
        unpack(files[name], out / "src" / name)
    check(out / "src/osvp/Cargo.lock", LOCK["cargo"])
    from quality import install
    provision(files, out / "tools")
    install(files, out / "tools")


if __name__ == "__main__":
    main(Path(sys.argv[1]).resolve())
