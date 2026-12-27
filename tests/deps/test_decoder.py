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

    def test_buffer_index(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            stock = (OUT / "src/ffmpeg/libavformat/seek.c").read_text().splitlines()
            changed = (COMPILED.parent / "seek.c").read_text().splitlines()
            self.assertEqual(stock[:194], changed[:194])
            self.assertEqual(stock[226:], changed[226 + len(changed) - len(stock):])
            for name, lines in (("original", stock), ("fast", changed)):
                fragment = lines[194:226 + len(lines) - len(stock)]
                self.assertEqual(fragment.count(stock[215]), 1)
                comparison = fragment.index(stock[215])
                fragment[comparison] = stock[215].replace("|| ", "|| (uint64_t)", 1)
                self.assertNotEqual(fragment[comparison], stock[215])
                (root / f"{name}.inc").write_text("\n".join(fragment) + "\n")
            executable = root / "index"
            subprocess.run(["/usr/bin/clang", "-std=c17", "-Wall", "-Wextra", "-Wconversion", "-Werror",
                            "-Wpedantic", "-Wshadow", "-I", root, Path(__file__).with_name("index.c"),
                            "-o", executable], check=True)
            subprocess.run([executable], check=True)

    def test_only_verified_inputs_and_fresh_outputs(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "src/ffmpeg/libavcodec"
            source.mkdir(parents=True)
            (root / "native/ffmpeg").mkdir(parents=True)
            for name in (COMMON, "mediacodec.c"):
                shutil.copyfile(SOURCE / name, source / name)
            index = root / "src/ffmpeg/libavformat/seek.c"
            index.parent.mkdir()
            shutil.copyfile(OUT / "src/ffmpeg/libavformat/seek.c", index)
            command: list[str | Path] = [sys.executable, "-B", ROOT / "scripts/decoder.py", root]
            subprocess.run(command, check=True)
            output = root / "native/ffmpeg/flow"
            self.assertEqual((output / COMMON).read_bytes(), COMPILED.read_bytes())
            self.assertNotEqual(subprocess.run(command, capture_output=True).returncode, 0)
            (output / COMMON).write_bytes(b"altered")
            self.assertNotEqual(subprocess.run([*command, "verify"], capture_output=True).returncode, 0)
            output.rename(root / "old")
            pristine = index.read_bytes()
            index.write_bytes((COMPILED.parent / "seek.c").read_bytes())
            self.assertNotEqual(subprocess.run(command, capture_output=True).returncode, 0)
            self.assertFalse(output.exists())
            index.write_bytes(pristine)
            (source / COMMON).write_bytes(COMPILED.read_bytes())
            self.assertNotEqual(subprocess.run(command, capture_output=True).returncode, 0)
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
