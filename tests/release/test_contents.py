from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]


def forbidden(path: Path, data: bytes) -> bool:
    if path.name.lower() in {"readme","license","copying",".ds_store"}: return True
    if path.suffix.lower() in {".md",".patch",".diff",".apk",".zip",".pem",".p12",".key",".jks",
             ".cer",".crt",".source",".so",".a",".mov",".mkv",".mp4",".log",".csv",".class",".pyc"}:
        return True
    if b"\x00" in data or b"-----BEGIN PRIVATE " + b"KEY-----" in data: return True
    patterns = [rb"/Users/[A-Za-z0-9._-]+/",rb"(?i)android-tv-opensvpflow-" + rb"prototype",
                rb"(?i)mi" + rb"tv-[a-z]{3,}", rb"192\.168\.31\.[0-9]+", rb"(?i)token\s*=\s*['\"][a-z0-9_-]{20,}"]
    return any(re.search(pattern,data) for pattern in patterns)


class Contents(unittest.TestCase):
    def test_forbidden_contents(self) -> None:
        for name,data in [("README.md",b""),("output.so",b"binary"),("extras",b"\x00"),
                ("output",b"/Users/" + b"example/movies"),("file.jks",b"sample")]:
            self.assertTrue(forbidden(Path(name),data))

    def test_release_has_no_private_material(self) -> None:
        for path in ROOT.rglob("*"):
            if ".git" in path.parts: continue
            self.assertFalse(path.is_symlink())
            if path.is_file():
                self.assertFalse(forbidden(path,path.read_bytes()),str(path.relative_to(ROOT)))

    def test_independent_build_paths(self) -> None:
        for script in ("release","check","verify-packages","build-android","build-mac"):
            path = ROOT/"scripts"/(script+".sh")
            self.assertTrue(path.is_file(),script)
            self.assertNotIn("$REF",path.read_text())


if __name__ == "__main__":
    unittest.main()
