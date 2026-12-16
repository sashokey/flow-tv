from pathlib import Path
import io
import sys
import tarfile
import tempfile
import unittest
from typing import override
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import inputs


class Members(unittest.TestCase):
    @override
    def setUp(self) -> None:
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def test_tar_safety(self) -> None:
        src = self.root / "example.tar"
        for name, link in [("root/../escape", None), ("/root/file", None),
                           ("root/alias", "file"), ("root/alias", "../../escape")]:
            with self.subTest(name=name, link=link):
                with tarfile.open(src, "w") as archive:
                    row = tarfile.TarInfo(name)
                    if link:
                        row.type, row.linkname = tarfile.SYMTYPE, link
                    archive.addfile(row, io.BytesIO())
                with self.assertRaises(ValueError):
                    inputs.inspect_tar(src)

    def test_zip_safety(self) -> None:
        src = self.root / "example.zip"
        for name in ("../escape", "/absolute", "root/../../escape", "root/link"):
            with self.subTest(name=name):
                with zipfile.ZipFile(src, "w") as archive:
                    row = zipfile.ZipInfo(name)
                    if name.endswith("/link"):
                        row.external_attr = 0o120777 << 16
                    archive.writestr(row, "target")
                with self.assertRaises(ValueError):
                    inputs.inspect_zip(src)

    def test_regular_archive(self) -> None:
        src = self.root / "regular.tar"
        with tarfile.open(src, "w") as archive:
            row = tarfile.TarInfo("package/content")
            row.size = 3
            archive.addfile(row, io.BytesIO(b"abc"))
        inputs.unpack(src, self.root / "out")
        self.assertEqual((self.root / "out/content").read_bytes(), b"abc")


if __name__ == "__main__":
    unittest.main()
