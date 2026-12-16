from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from typing import override

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from inputs import parse_lock

ROOT = Path(__file__).resolve().parents[2]
LOCK = parse_lock((ROOT / "dependencies.lock").read_bytes())
BUILD = Path(sys.argv.pop(1)).resolve()
CACHE = Path(os.environ.get("FLOW_CACHE", BUILD / "archives"))


class HostTools(unittest.TestCase):
    @override
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        home = Path(temp.name)
        self.project = home / "repo"
        self.cache = home / "inputs"
        self.out = home / "build"
        self.fake = home / "other"
        self.fake.mkdir()
        self.cache.mkdir()
        shutil.copytree(ROOT / "scripts", self.project / "scripts")
        shutil.copyfile(ROOT / "dependencies.lock", self.project / "dependencies.lock")
        for name in LOCK["toolHashes"]:
            if name != "rcodesign":
                shutil.copyfile(CACHE / name, self.cache / name)
        (self.project / "scripts/fetch.sh").write_text(
            'set -euo pipefail\nfor tool in go aapt2 d8 apksigner zipalign rcodesign; do command -v "$tool"; done\n'
            'echo "$ANDROID_JAR"\necho "$GOROOT"\necho "$GOTOOLCHAIN"\nexit 47\n')

    def attempt(self, **env: str) -> subprocess.CompletedProcess[str]:
        values = {**os.environ, "FLOW_CACHE": str(self.cache), "PATH": str(self.fake) + os.pathsep + os.environ["PATH"]}
        for key in ("FLOW_STORE", "FLOW_PASSWORD", "FLOW_MAC_STORE", "FLOW_MAC_PASSWORD",
                    "FLOW_ANDROID_SHA256", "FLOW_MAC_SHA256"):
            values[key] = "unused"
        values.update(env)
        return subprocess.run(["bash", "scripts/release.sh", self.out], cwd=self.project, env=values,
                              text=True, capture_output=True, timeout=60)

    def rejected(self, result: subprocess.CompletedProcess[str], item: str) -> None:
        self.assertNotIn(result.returncode, (0, 47), item)
        self.assertIn(item, result.stderr)

    def test_bad_go_archive(self) -> None:
        self.corrupt("go-darwin-arm64.tar.gz")

    def test_bad_build_tools(self) -> None:
        self.corrupt("build-tools_r37_macosx.zip")

    def test_bad_platform(self) -> None:
        self.corrupt("platform-37.2_r02.zip")

    def corrupt(self, name: str) -> None:
        target = self.cache / name
        target.unlink()
        target.write_bytes(b"partial")
        self.rejected(self.attempt(), name)

    def test_wrong_jar(self) -> None:
        jar = self.fake / "android.jar"
        jar.write_bytes(b"substitution")
        self.rejected(self.attempt(ANDROID_JAR=str(jar)), "android.jar")

    def test_shadow_tools(self) -> None:
        for name in ("go", "aapt2", "d8", "zipalign", "apksigner", "rcodesign"):
            with self.subTest(tool=name):
                fake = self.fake / name
                fake.write_text('#!/bin/sh\ntouch "$0.executed"\n')
                fake.chmod(0o755)
                self.rejected(self.attempt(), name)
                self.assertFalse(Path(str(fake) + ".executed").exists())
                fake.unlink()
                if self.out.exists():
                    shutil.rmtree(self.out)

    def test_fresh_tool_paths(self) -> None:
        result = self.attempt(ANDROID_JAR="", GOROOT=str(self.fake), GOTOOLCHAIN="auto")
        self.assertEqual(result.returncode, 47, result.stderr)
        lines = result.stdout.splitlines()
        host = (self.out / "host").resolve()
        self.assertEqual(lines[-1], "local")
        self.assertEqual(len(lines), 9)
        for name in lines[:-1]:
            path = Path(name).resolve()
            self.assertTrue(path.is_relative_to(host) and path.exists(), name)
        self.assertEqual(Path(lines[0]), Path(lines[-2]) / "bin/go")
        self.assertEqual(Path(lines[6]).name, "android.jar")


if __name__ == "__main__":
    unittest.main()
