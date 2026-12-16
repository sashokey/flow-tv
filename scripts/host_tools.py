from pathlib import Path
import hashlib
import os
import shutil
import sys
import subprocess
import platform

from inputs import LOCK, ROOT, archive, check, unpack, unzip


GO = "go-darwin-arm64.tar.gz"
BUILD = "build-tools_r37_macosx.zip"
PLATFORM = "platform-37.2_r02.zip"
ANDROID = "https://dl.google.com/android/repository/"


def acquire(cache: Path, name: str, url: str) -> Path:
    return archive(cache, {"file": name, "url": url, "sha256": LOCK["toolHashes"][name]})


def reject_shadow(candidate: str | None, verified: Path) -> None:
    if not verified.is_file() or verified.is_symlink():
        raise ValueError(verified.name)
    if candidate:
        with verified.open("rb") as stream:
            expected = hashlib.file_digest(stream, "sha256").hexdigest()
        check(Path(candidate).resolve(), expected)


def prepare(out: Path) -> None:
    cache = Path(os.environ.get("FLOW_CACHE", out / "archives")).resolve()
    cache.mkdir(parents=True, exist_ok=True)
    signer = shutil.which("rcodesign")
    if not signer:
        raise ValueError("rcodesign")
    check(Path(signer).resolve(), LOCK["toolHashes"]["rcodesign"])
    go = acquire(cache, GO, f'https://go.dev/dl/go{LOCK["tools"]["go"]}.darwin-arm64.tar.gz')
    build = acquire(cache, BUILD, ANDROID + BUILD)
    sdk_platform = acquire(cache, PLATFORM, ANDROID + PLATFORM)
    host = out / "host"
    host.mkdir()
    unpack(go, host / "go")
    for sdk in (build, sdk_platform):
        unzip(sdk, host)
    (host / "bin").mkdir()
    shutil.copyfile(signer, host / "bin/rcodesign")
    check(host / "bin/rcodesign", LOCK["toolHashes"]["rcodesign"])
    (host / "bin/rcodesign").chmod(0o755)
    reject_shadow(shutil.which("go"), host / "go/bin/go")
    for name in ("aapt2", "d8", "zipalign", "apksigner"):
        reject_shadow(shutil.which(name), host / "android-37.0" / name)
    reject_shadow(os.environ.get("ANDROID_JAR"), host / "android-37.2/android.jar")


def verify_jdk() -> None:
    compiler = shutil.which("javac")
    if not compiler:
        raise ValueError("javac")
    home = Path(compiler).resolve().parents[1]
    for name, digest in LOCK["javaFiles"].items():
        check(home / name, digest)
    for name in ("java", "javac"):
        binary = shutil.which(name)
        if not binary or Path(binary).resolve() != home / "bin" / name:
            raise ValueError(name)
    if os.environ.get("JAVA_HOME") and Path(os.environ["JAVA_HOME"]).resolve() != home:
        raise ValueError("JAVA_HOME")
    version = subprocess.check_output(["javac", "-Xlint:all", "-Werror", "-version"], text=True).strip()
    if version != "javac " + LOCK["tools"]["jdk"]:
        raise ValueError(version)


def verify(host: Path) -> None:
    for name in ("lint", "check", "build-android", "build-mac", "test-mac", "test-android",
                 "test-launch", "build-engine", "test-deps", "cgo-clang", "mac-env", "link-player",
                 "verify-packages"):
        script = f"scripts/{name}.sh"
        check(ROOT / script, LOCK["patchTools"][script])
    for name, digest in LOCK["hostFiles"].items():
        check(host / name, digest)
    verify_jdk()
    if platform.python_version() != LOCK["tools"]["python"]:
        raise ValueError("python")
    xcode = subprocess.check_output(["/usr/bin/xcodebuild", "-version"], text=True).splitlines()
    if xcode != ["Xcode " + LOCK["tools"]["xcode"], "Build version " + LOCK["tools"]["xcodeBuild"]]:
        raise ValueError(xcode)


if __name__ == "__main__":
    if sys.argv[1] == "--verify":
        verify(Path(sys.argv[2]))
    else:
        prepare(Path(sys.argv[1]).resolve())
