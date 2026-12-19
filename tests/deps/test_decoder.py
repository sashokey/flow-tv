from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

OUT = Path(sys.argv.pop(1)).resolve()
ROOT = Path(__file__).resolve().parents[2]
SOURCE = OUT / "src/ffmpeg/libavcodec"
COMMON = "mediacodecdec_common.c"
COMPILED = OUT / "native/ffmpeg/flow" / COMMON


class LateBuffer(unittest.TestCase):
    def test_return_after_decoder_close(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            common = COMPILED.read_text().splitlines()
            release = (SOURCE / "mediacodec.c").read_text().splitlines()
            (root / "context.inc").write_text(common[848] + "\n")
            (root / "release.inc").write_text("\n".join(release[87:104]) + "\n")
            executable = root / "release"
            subprocess.run(["/usr/bin/clang", "-std=c17", "-Wall", "-Wextra", "-Wconversion", "-Werror",
                            "-Wpedantic", "-Wshadow", "-I", root, Path(__file__).with_name("release.c"),
                            "-o", executable], check=True)
            result = subprocess.run([executable], check=False)
            self.assertEqual(result.returncode, 0, "Released frame still references the closed decoder")

    def test_only_verified_inputs_and_fresh_outputs(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "src/ffmpeg/libavcodec"
            source.mkdir(parents=True)
            (root / "native/ffmpeg").mkdir(parents=True)
            for name in (COMMON, "mediacodec.c"):
                shutil.copyfile(SOURCE / name, source / name)
            command: list[str | Path] = [sys.executable, "-B", ROOT / "scripts/decoder.py", root]
            subprocess.run(command, check=True)
            output = root / "native/ffmpeg/flow"
            self.assertEqual((output / COMMON).read_bytes(), COMPILED.read_bytes())
            self.assertNotEqual(subprocess.run(command, capture_output=True).returncode, 0)
            (output / COMMON).write_bytes(b"altered")
            self.assertNotEqual(subprocess.run([*command, "verify"], capture_output=True).returncode, 0)
            output.rename(root / "old")
            (source / COMMON).write_bytes(COMPILED.read_bytes())
            self.assertNotEqual(subprocess.run(command, capture_output=True).returncode, 0)
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
