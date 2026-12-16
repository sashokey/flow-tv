from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from typing import override

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from inputs import parse_lock


ROOT = Path(__file__).resolve().parents[1]
TOOL = ROOT / "patches.py"


def invoke(root: Path, *args: str | Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run([sys.executable, "-B", "-Werror", root / "patches.py", *args],
                          text=True, capture_output=True, timeout=60)


class HelpTests(unittest.TestCase):
    def test_help_requires_no_workspace(self) -> None:
        result = invoke(ROOT)
        self.assertEqual(result.returncode, 0, result.stderr)
        for word in ("prepare", "status", "diff", "generate", "verify"):
            self.assertIn(word, result.stdout)

    def test_reject_alias_of_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / "project"
            root.mkdir()
            alias = root.with_name("PROJECT")
            if not alias.exists():
                alias.symlink_to(root, target_is_directory=True)
            shutil.copyfile(TOOL, root / TOOL.name)
            shutil.copyfile(ROOT / "dependencies.lock", root / "dependencies.lock")
            for flag in ("--work", "--cache"):
                result = invoke(root, "status", flag, alias / "new")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("outside", result.stderr)

    def test_reject_workspace_in_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            shutil.copyfile(TOOL, root / TOOL.name)
            shutil.copyfile(ROOT / "dependencies.lock", root / "dependencies.lock")
            work = root / "scratch"
            result = invoke(root, "prepare", "--work", work)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("outside", result.stderr)
            self.assertFalse(work.exists())


class LocalWorkflow(unittest.TestCase):
    @override
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        home = Path(temp.name)
        self.root = home / "working checkout"
        self.root.mkdir()
        for name in ("scripts", "patches", "opensvpflow", "dependencies.lock", "patches.py"):
            src = ROOT / name
            if src.is_dir():
                shutil.copytree(src, self.root / name)
            elif src.exists():
                shutil.copyfile(src, self.root / name)
        self.work = home / "editable sources"
        self.cache = home / "cache"
        self.cache.mkdir()
        self.file = self.work / "engine/crates/svpflow2/src/reference.rs"

    def run_tool(self, *args: str | Path, ok: bool = True) -> str:
        result = invoke(self.root, *args, "--work", self.work, "--cache", self.cache)
        self.assertEqual(result.returncode == 0, ok, result.stderr or result.stdout)
        return result.stdout + result.stderr

    def test_status_works_offline_before_prepare(self) -> None:
        self.assertIn("prepare", self.run_tool("status"))
        self.assertFalse(self.work.exists())

    def test_bad_cache_is_not_replaced(self) -> None:
        lock = parse_lock((self.root / "dependencies.lock").read_bytes())
        archive = self.cache / (lock["editor"]["commit"] + ".tar.gz")
        archive.write_bytes(b"corrupt")
        self.assertIn("SHA-256", self.run_tool("prepare", ok=False))
        self.assertEqual(archive.read_bytes(), b"corrupt")
        self.assertFalse(self.file.exists())


class GeneratorTests(unittest.TestCase):
    @override
    def setUp(self) -> None:
        sys.path.insert(0, str(ROOT))
        self.addCleanup(sys.path.remove, str(ROOT))
        import patches
        self.module = patches
        self.upstream = "let source_value = sample(source_coordinate, order);\n"
        self.line = "let interpolation_phase = sample(data, position);"
        self.stock = {"a.rs": self.upstream + "last\n", "b.rs": self.line + "\n"}

    def render(self, replacement: str) -> tuple[bytes, bytes]:
        data = {n: v.encode() for n, v in self.stock.items()}
        literals = self.module.References(data)
        script = self.module.make_patch(data["a.rs"], replacement.encode(), literals)
        return script, self.module.expand(script, data)

    def test_patch_references_moved_code(self) -> None:
        script, resolved = self.render(self.line + "\n" + self.upstream)
        self.assertNotIn(b"interpolation_phase", script)
        self.assertIn(self.line.encode(), resolved)

    def test_escaped_insert_and_deletion(self) -> None:
        import subprocess
        replacement = "hello \\\\ & / \u00e9\n\n" + self.upstream.replace("order", "reverse")
        script, resolved = self.render(replacement)
        self.assertNotIn(b"source_coordinate", script)
        with tempfile.TemporaryDirectory() as folder:
            patch = Path(folder) / "sample.sed"
            patch.write_bytes(resolved)
            actual = subprocess.check_output(["/usr/bin/sed", "-E", "-f", patch],
                                             input=self.stock["a.rs"].encode())
        self.assertEqual(actual, replacement.encode())

    def test_refuse_source_reference_in_an_edit(self) -> None:
        with self.assertRaises(ValueError):
            self.render("@{a.rs:1}\n")

    def test_literal_source_in_a_patch_is_rejected(self) -> None:
        source = {"a.rs": self.upstream.encode()}
        for line in (self.upstream, self.upstream.replace(" ", "")):
            with self.assertRaises(ValueError):
                self.module.check_literals(source, {"a.sed": ("1i\\\n" + line).encode()})
        self.module.check_literals(source, {"a.sed": b"1i\\\n@{a.rs:1}\n"})

    def test_invalid_source_encoding_fails(self) -> None:
        for text in ("", "no newline", "nul\0\n", "windows\r\n"):
            with self.assertRaises(ValueError):
                self.render(text)

    def test_unknown_reference(self) -> None:
        with self.assertRaises(ValueError):
            self.module.expand(b"@{b.rs:7}", {"b.rs": b"one\n"})
