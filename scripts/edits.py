from pathlib import Path
import shutil
import subprocess
import sys
from inputs import ROOT, LOCK, check

EDITS = {
    "openssl/include/crypto/asn1.h": "asn1",
    "ffmpeg/libavcodec/mpegvideo_enc.c": "mpeg",
    "ffmpeg/libavcodec/srtenc.c": "subtitles",
    "ffmpeg/libavformat/rawdec.c": "raw",
    "ffmpeg/libavformat/tls_openssl.c": "tls",
    "ffmpeg/libswscale/uops_tmpl.c": "swap",
    "fribidi/lib/fribidi-bidi.c": "bidi",
    "harfbuzz/src/meson.build": "harfbuzz",
    "placebo/src/meson.build": "prefix",
    "mpv/TOOLS/matroska.py": "ebml",
    "osvp/crates/svpflow1/src/analyse/gpu.rs": "atomic1",
    "osvp/crates/svpflow2/src/gpu.rs": "atomic2",
    "meson/mesonbuild/mlog.py": "logger",
    "glad/glad/parse.py": "glad",
}
PYTHON = {"meson", "glad"}


def script(name: str) -> Path:
    return Path("scripts/edits") / (name + ".sed")


def validate_scripts(root: Path = ROOT) -> None:
    check(root / "scripts/edits.py", LOCK["patchTools"]["scripts/edits.py"])
    if set((root / "scripts/edits").iterdir()) != {root / script(name) for name in EDITS.values()}:
        raise ValueError("Unexpected dependency edits")
    for name in EDITS.values():
        path = script(name)
        check(root / path, LOCK["patchTools"][str(path)])


def apply(source: Path, target: Path, name: str, original: str, expected: str) -> None:
    check(source, original)
    patch = script(name)
    check(ROOT / patch, LOCK["patchTools"][str(patch)])
    with target.open("xb") as stream:
        subprocess.run(["/usr/bin/sed", "-E", "-f", ROOT / patch, source],
                       env={"LC_ALL": "C"}, stdout=stream, check=True)
    check(target, expected)


def destination(out: Path, relative: str) -> Path:
    package, path = relative.split("/", 1)
    if package in PYTHON:
        return out / "tools/python" / path
    return out / "adjusted" / relative


def verify(out: Path, engine: bool = False) -> None:
    validate_scripts()
    for relative in EDITS:
        check(out / "src" / relative, LOCK["materials"]["src/" + relative])
        digest = LOCK["patchOutputs"]["adjusted/" + relative]
        check(destination(out, relative), digest)
        if engine and relative.startswith("osvp/"):
            check(out / "port/engine" / relative.removeprefix("osvp/"), digest)


def prepare(out: Path) -> None:
    validate_scripts()
    folder = out / "adjusted"
    folder.mkdir()
    for name in LOCK["sources"]:
        shutil.copytree(out / "src" / name, folder / name, symlinks=True)
    for relative, name in EDITS.items():
        pristine = out / "src" / relative
        target = destination(out, relative)
        original = LOCK["materials"]["src/" + relative]
        check(target, original)
        if relative.split("/", 1)[0] in PYTHON:
            pristine.parent.mkdir(parents=True, exist_ok=True)
            target.rename(pristine)
        else:
            target.unlink()
        apply(pristine, target, name, original, LOCK["patchOutputs"]["adjusted/" + relative])
    verify(out)


def engine_sources(out: Path) -> None:
    verify(out)
    for relative in EDITS:
        if relative.startswith("osvp/"):
            target = out / "port/engine" / relative.removeprefix("osvp/")
            check(target, LOCK["materials"]["src/" + relative])
            shutil.copyfile(destination(out, relative), target)
    verify(out, True)


def headers(out: Path, package: str) -> None:
    base = out / "native" / package
    prefix = "native/" + package + "/"
    targets = [name.removeprefix(prefix) for name in LOCK["patchOutputs"] if name.startswith(prefix)
               and name.endswith((".hh", ".h"))]
    if not targets or package not in ("harfbuzz", "placebo"):
        raise ValueError(package)
    for name, digest in LOCK["materials"].items():
        if name.startswith("src/" + package + "/") and name.endswith(".rl"):
            check(out / "adjusted" / name.removeprefix("src/"), digest)
    build = [name for name in targets if not name.endswith("/egl.h")]
    subprocess.run(["ninja", "-C", base, *build], check=True)
    for target in targets:
        expected = LOCK["patchOutputs"][prefix + target]
        check(base / target, expected)
        if package == "harfbuzz":
            check(out / "adjusted/harfbuzz" / target, expected)


if __name__ == "__main__":
    folder = Path(sys.argv[1]).resolve()
    match sys.argv[2:]:
        case ["prepare"]:
            prepare(folder)
        case ["engine"]:
            engine_sources(folder)
        case ["verify"]:
            verify(folder)
        case ["headers", package]:
            headers(folder, package)
        case ["compiled"]:
            verify(folder, True)
        case _:
            sys.exit("Unknown dependency verification step")
