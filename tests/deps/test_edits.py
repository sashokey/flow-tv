from pathlib import Path
import shutil
import sys
import tempfile
import unittest
from typing import override

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(sys.argv.pop(1)).resolve()
sys.path.insert(0, str(ROOT / "scripts"))
import edits
from inputs import LOCK, check


class Edits(unittest.TestCase):
    @override
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)

    def test_build_inputs(self) -> None:
        edits.verify(OUT, True)
        for name, digest in LOCK["patchOutputs"].items():
            if name.startswith(("native/harfbuzz/", "native/placebo/")):
                check(OUT / name, digest)

    def test_exact_inputs_only(self) -> None:
        for relative, name in edits.EDITS.items():
            source = self.folder / name
            output = source.with_suffix(".out")
            original = LOCK["materials"]["src/" + relative]
            expected = LOCK["patchOutputs"]["adjusted/" + relative]
            shutil.copyfile(OUT / "src" / relative, source)
            edits.apply(source, output, name, original, expected)
            self.assertEqual(output.read_bytes(), edits.destination(OUT, relative).read_bytes())
            with self.assertRaises(FileExistsError):
                edits.apply(source, output, name, original, expected)
            with self.assertRaises(ValueError):
                edits.apply(output, self.folder / "again", name, original, expected)
            output.write_bytes(b"bad output")
            with self.assertRaises(ValueError):
                check(output, expected)
            source.write_bytes(b"bad input")
            with self.assertRaises(ValueError):
                edits.apply(source, self.folder / "again", name, original, expected)

    def test_corrupt_edit(self) -> None:
        shutil.copytree(ROOT / "scripts", self.folder / "scripts")
        edits.validate_scripts(self.folder)
        (self.folder / edits.script("swap")).write_bytes(b"1d")
        with self.assertRaises(ValueError):
            edits.validate_scripts(self.folder)


if __name__ == "__main__":
    unittest.main()
