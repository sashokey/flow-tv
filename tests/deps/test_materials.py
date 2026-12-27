from pathlib import Path
import ast
import hashlib
import re
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from inputs import parse_lock
from validation import array, read_json, record, text, toml

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(sys.argv.pop(1)).resolve()
LOCK = parse_lock((ROOT / "dependencies.lock").read_bytes())
NOTICES = OUT / "notices"
RELINK = OUT / "relink"
import notices


def sha(path: Path) -> str:
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


class Materials(unittest.TestCase):
    def test_external_text_only(self) -> None:
        tree = ast.parse((ROOT / "scripts/notices.py").read_text())
        for node in ast.walk(tree):
            if isinstance(node, ast.Constant) and isinstance(node.value, (str, bytes)):
                text = node.value if isinstance(node.value, str) else node.value.decode()
                self.assertNotRegex(text, r"(?i)copyright\s+[©(0-9]|modified by\s|changes to\s|licensed under|all rights reserved|spdx-license-identifier")
        self.assertFalse(any(isinstance(n, ast.Name) and n.id in {"CREDITS", "CHANGES"}
                             for n in ast.walk(tree)))

    def test_derived_credits(self) -> None:
        credits = (NOTICES / "credits.txt").read_text()
        font = OUT / "src/freetype"
        template = (font / "docs/FTL.TXT").read_text().split('"""')[1]
        years = re.search(r"\d{4}-(\d{4}) by", (font / "README").read_text())
        if years is None:
            self.fail("Missing year")
        year = years[1]
        self.assertIn(" ".join(template.replace("<year>", year).split()), credits)
        meta = OUT / "src/osvp/crates/svpflow2/Cargo.toml"
        package = record(toml(meta.read_text())["package"])
        for word in [*(text(a) for a in array(package["authors"])), text(package["license"]), "ffmpeg", "mpv", "openssl"]:
            self.assertIn(word.lower(), credits.lower())
        for name in LOCK["sources"]:
            self.assertIn(name, credits)
            self.assertEqual(sha(RELINK / "src" / LOCK["archives"][name]["file"]),
                             LOCK["archives"][name]["sha256"])
            for rel in notices.FILES[name]:
                expected = sha(OUT / "src" / name / rel)
                self.assertEqual(sha(NOTICES / name / Path(rel).name), expected)

    def test_change_records(self) -> None:
        index = NOTICES / "osvp/CHANGES"
        self.assertEqual(index.read_bytes(), (RELINK / "modified/CHANGES").read_bytes())
        records = [record(item) for item in array(read_json(index.read_bytes()))]
        names = {Path(text(item["path"])).name for item in records}
        expected_names = {"lib.rs", "reference.rs", "gles.rs", "metric.rs", "host.rs", "flow_shader.h"}
        self.assertEqual(names, expected_names)
        for item in records:
            name = Path(text(item["path"])).name
            self.assertEqual(item["by"], text(record(read_json((ROOT / "locales/en.json").read_bytes()))["app_name"]))
            self.assertIn(text(item["revision"]), LOCK["archives"]["osvp"]["url"])
            self.assertEqual(item["operation"], "modified" if name in LOCK["inputs"] else "added")
            self.assertEqual(item["before"], LOCK["inputs"].get(name))
            expected = LOCK["release"]["render/flow_shader.h"] if name == "flow_shader.h" else LOCK["generated"][name]
            self.assertEqual(item["after"], expected)
            wrapped = (RELINK / "modified" / text(item["path"])).read_bytes()
            first, body = wrapped.split(b"\n", 1)
            for value in (item["by"], item["operation"], item["revision"]):
                self.assertIn(text(value).encode(), first)
            self.assertEqual(hashlib.sha256(body).hexdigest(), expected)

    def test_transitive_and_relink_inputs(self) -> None:
        crates = {p.name: sha(p) for p in (RELINK / "crates").glob("*.crate")}
        self.assertEqual(crates, LOCK["crates"])
        for name in crates:
            self.assertTrue(any((NOTICES / "rust" / Path(name).stem).glob("LICENSE*")))
        for rel in ["ndk/NOTICE", "ndk/NOTICE.toolchain", "rust/COPYRIGHT-library.html"]:
            self.assertGreater((NOTICES / rel).stat().st_size, 1000)
        files = [p for p in NOTICES.rglob("*") if p.is_file()]
        for p in files:
            self.assertEqual(sha(p), sha(RELINK / "notices" / p.relative_to(NOTICES)))
        for p in (OUT / "prefix/lib").glob("*.a"):
            self.assertEqual(sha(p), sha(RELINK / "static" / p.name))
        for rel in ("android/native/player.cpp", "scripts/link-player.sh", "opensvpflow/generate.py"):
            self.assertEqual(sha(RELINK / rel), sha(ROOT / rel))

    def test_unverified_notice_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "document"
            src.write_bytes(b"first")
            expected = sha(src)
            src.write_bytes(b"altered")
            with self.assertRaises(ValueError):
                notices.copy_verified(src, Path(tmp) / "output", expected)
            self.assertFalse((Path(tmp) / "output").exists())


if __name__ == "__main__":
    unittest.main()
