from pathlib import Path
import hashlib
import shutil
import subprocess
import sys
import tempfile
import unittest
from typing import override

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from inputs import parse_lock
from validation import array, read_json, record, text

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(sys.argv.pop(1)).resolve()
STOCK = OUT / "src/osvp"
REL = Path("crates/svpflow2/src")


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inventory(root: Path) -> dict[Path, str]:
    return {f.relative_to(root): digest(f) for f in root.rglob("*") if f.is_file()}


class Transform(unittest.TestCase):
    @override
    def setUp(self) -> None:
        self.tool = ROOT / "scripts/transform.sh"
        self.assertTrue(self.tool.is_file())
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.dest = Path(self.temp.name) / "generated files"

    def run_transform(self, src: Path, dest: Path) -> subprocess.CompletedProcess[bytes]:
        return subprocess.run(["bash", self.tool, src, dest], capture_output=True)

    def test_wrong_input_rejected(self) -> None:
        source = self.dest.parent / "damaged"
        shutil.copytree(STOCK, source)
        with (source/REL/"gpu.rs").open("ab") as f:
            f.write(b"x")
        self.assertNotEqual(self.run_transform(source,self.dest).returncode,0)
        self.assertFalse((self.dest/"flow_shader.h").exists())

    def test_changed_motion_input_rejected(self) -> None:
        source = self.dest.parent / "damaged"
        shutil.copytree(STOCK, source)
        with (source / "crates/svpflow1/src/analyse/metric.rs").open("ab") as file:
            file.write(b"x")
        result = self.run_transform(source,self.dest)
        self.assertNotEqual(result.returncode,0)
        self.assertIn(b"metric.rs",result.stderr)
        self.assertFalse((self.dest / "engine").exists())

    def test_corrupted_cache(self) -> None:
        import os
        cache = self.dest.parent / "cache"
        cache.mkdir()
        entries = parse_lock((ROOT / "dependencies.lock").read_bytes())["archives"]
        first = next(iter(entries.values()))
        (cache / first["file"]).write_bytes(b"partial")
        result = subprocess.run([sys.executable, "-B", "-Werror", ROOT/"scripts/inputs.py", self.dest],
            env={**os.environ,"FLOW_CACHE": str(cache)}, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(first["file"], result.stderr.decode())
        self.assertFalse((self.dest/"src").exists())

    def test_stock_build(self) -> None:
        build = OUT / "native"
        commands = [record(entry) for entry in array(read_json((build/"mpv/compile_commands.json").read_bytes()))]
        files = {Path(text(row["file"])).name for row in commands}
        self.assertIn("vo_mediacodec_embed.c",files)
        self.assertIn("ao_audiotrack.c",files)
        self.assertTrue(files.isdisjoint({"ao_jack.c","ao_oss.c","stream_cdda.c","stream_dvdnav.c",
            "vo_caca.c","vo_direct3d.c","vo_vaapi.c","vo_vdpau.c","vo_x11.c","vo_xv.c","x11_common.c"}))
        for row in commands:
            self.assertNotIn("--wrap", text(row.get("command", "")))
        options = (build/"ffmpeg/config.h").read_text()
        for key in ["GPL", "NONFREE"]:
            self.assertIn("#define CONFIG_"+key+" 0", options)

    def test_external_expressions(self) -> None:
        names = {path.name: path.read_text() for path in (ROOT / "opensvpflow").iterdir()}
        shader = names["synthesis.glsl"]
        dispatch = names["dispatch.rs"]
        gpu = (STOCK / REL / "gpu.rs").read_text().splitlines()
        source = (STOCK / REL / "reference.rs").read_text().splitlines()
        pair = "".join(gpu[2836].split()[1:])
        self.assertNotIn(pair, "".join(shader.split()))
        self.assertNotIn(source[673].strip().split("(")[0], dispatch)
        self.assertNotIn(source[1268].split("=")[1].strip(), dispatch)

    def test_gles_dispatch(self) -> None:
        reference = (OUT / "port/engine" / REL / "reference.rs").read_text()
        self.assertEqual(reference.count("crate::gles::cut("), 1)
        self.assertEqual(reference.count("crate::gles::queue("), 1)
        self.assertIn("!crate::gles::active() &&", reference)
        self.assertIn("(neighbors_ok || crate::gles::active())", reference)
        self.assertIn("crate::gles::active() && !neighbors_ok", reference)
        self.assertLess(reference.index("crate::gles::queue("), reference.index("PackedVectors {"))

    def test_patch_instructions_pinned(self) -> None:
        lock = parse_lock((ROOT / "dependencies.lock").read_bytes())
        scripts = lock["patchTools"]
        for path in (ROOT / "opensvpflow").iterdir():
            self.assertEqual(digest(path), scripts[str(path.relative_to(ROOT))])
        for file in ("scripts/transform.sh", "scripts/verify-engine.py", "scripts/link-player.sh"):
            self.assertEqual(digest(ROOT / file), scripts[file])

    def test_altered_instructions_rejected_before_patch(self) -> None:
        project = self.dest.parent / "candidate"
        project.mkdir()
        shutil.copyfile(ROOT / "patches.py", project / "patches.py")
        for name in ("scripts", "opensvpflow", "patches"):
            shutil.copytree(ROOT / name, project / name)
        shutil.copyfile(ROOT / "dependencies.lock", project / "dependencies.lock")
        with (project / "opensvpflow/dispatch.rs").open("a") as out:
            out.write(" ")
        result = subprocess.run(["bash", project / "scripts/transform.sh", STOCK, self.dest],
                                capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.dest / "engine").exists())

    def test_patch_applied_once(self) -> None:
        before = inventory(STOCK)
        result = self.run_transform(STOCK, self.dest)
        self.assertEqual(result.returncode,0,result.stderr.decode())
        self.assertEqual(before, inventory(STOCK))
        after = inventory(self.dest/"engine")
        updated = {key for key in before.keys() | after.keys() if before.get(key) != after.get(key)}
        expected = {REL / name for name in ["lib.rs","reference.rs","gles.rs"]}
        expected.add(Path("crates/svpflow1/src/analyse/metric.rs"))
        expected.add(Path("crates/svpflow-capi/src/host.rs"))
        self.assertEqual(updated, expected)
        self.assertNotEqual(self.run_transform(self.dest/"engine",self.dest.parent/"again").returncode,0)
        self.assertNotEqual(self.run_transform(STOCK,self.dest).returncode,0)
        hashes = parse_lock((ROOT/"dependencies.lock").read_bytes())["generated"]
        for name,value in hashes.items():
            module = Path("crates/svpflow1/src/analyse") if name == "metric.rs" else REL
            if name == "host.rs":
                module = Path("crates/svpflow-capi/src")
            path = self.dest/"flow_shader.h" if name=="flow_shader.h" else self.dest/"engine"/module/name
            self.assertEqual(digest(path),value,name)

    def test_binary_privacy(self) -> None:
        for name in ["libopen_svpflow.so","libsvpflow1_vs.so","libsvpflow2_vs.so","libmpv.so"]:
            data = (OUT / "dist" / name).read_bytes()
            self.assertFalse(any(token in data for token in [b"/Users/", str(OUT).encode(), b"/private/var/folders/"]), name)

    def test_release_shader(self) -> None:
        lock = parse_lock((ROOT / "dependencies.lock").read_bytes())
        header = OUT / "render/flow_shader.h"
        if not header.exists():
            subprocess.run([sys.executable, "-B", "-Werror", ROOT / "opensvpflow/render.py", OUT], check=True)
        self.assertEqual(digest(header), lock["release"]["render/flow_shader.h"])
        self.assertNotEqual(digest(header), lock["generated"]["flow_shader.h"])

    def test_changed_release_shader_stops_link(self) -> None:
        project = self.dest.parent / "project"
        project.mkdir()
        shutil.copyfile(ROOT / "patches.py", project / "patches.py")
        for folder in ("scripts", "opensvpflow", "patches"):
            shutil.copytree(ROOT / folder, project / folder)
        shutil.copyfile(ROOT / "dependencies.lock", project / "dependencies.lock")
        generator = project / "opensvpflow/render.py"
        with generator.open("a") as source:
            source.write('\nwith (dest / "flow_shader.h").open("a") as f: f.write(" ")\n')
        output = self.dest
        (output / "src").mkdir(parents=True)
        (output / "src/osvp").symlink_to(STOCK, target_is_directory=True)
        compiler = output / "tools/bin/armv7a-linux-androideabi34-clang++"
        compiler.parent.mkdir(parents=True)
        compiler.write_text('#!/bin/sh\ntouch "$0.called"\nexit 1\n')
        compiler.chmod(0o755)
        result = subprocess.run(["bash", project / "scripts/link-player.sh", output, output / "dex"],
                                capture_output=True, cwd=project)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(Path(str(compiler) + ".called").exists(), "unexpected compiler invocation")
        self.assertIn(b"flow_shader.h", result.stderr)

    def test_source_and_notices(self) -> None:
        lock = parse_lock((ROOT / "dependencies.lock").read_bytes())
        for name in lock["sources"]:
            self.assertTrue(any((OUT/"notices"/name).rglob("*")),name)
        self.assertTrue((OUT/"notices/osvp/CHANGES").is_file())
        self.assertTrue((OUT/"relink/src/osvp.tar.gz").is_file())
        self.assertEqual(digest(OUT/"relink/src/ffmpeg.tar.gz"),lock["archives"]["ffmpeg"]["sha256"])

    def test_modified_libraries_and_decoder_source(self) -> None:
        names = {"libmpv.so", "libopen_svpflow.so", "libsvpflow1_vs.so", "libsvpflow2_vs.so"}
        equal = {name for name in names if digest(OUT/"stock"/name) == digest(OUT/"dist"/name)}
        self.assertFalse(equal)
        capi = OUT / "rust-gles/armv7-linux-androideabi/release/libopen_svpflow.so"
        self.assertEqual(digest(OUT / "dist/libopen_svpflow.so"), digest(capi))
        engine = "libsvpflow1_vs.so"
        patched = OUT/"rust-gles/armv7-linux-androideabi/release"/engine
        self.assertEqual(digest(OUT/"dist"/engine),digest(patched))
        marker = OUT / "notices/ffmpeg/CHANGES"
        changed = OUT / "relink/modified/ffmpeg/libavcodec/mediacodecdec_common.c"
        entries = array(read_json(marker.read_bytes()))
        self.assertEqual(len(entries), 2)
        index = record(entries[1])
        file = OUT / "relink/modified/ffmpeg/libavformat/seek.c"
        generated = OUT / "native/ffmpeg/flow/seek.c"
        self.assertEqual(index["before"], digest(OUT / "src/ffmpeg/libavformat/seek.c"))
        self.assertEqual(index["after"], digest(generated))
        self.assertEqual(file.read_bytes().split(b"\n", 1)[1], generated.read_bytes())
        record_data = record(entries[0])
        self.assertEqual(record_data["after"],digest(OUT / "native/ffmpeg/flow" / changed.name))
        self.assertEqual(record_data["before"],digest(OUT / "src/ffmpeg/libavcodec" / changed.name))
        self.assertEqual(changed.read_bytes().split(b"\n",1)[1],
                         (OUT / "native/ffmpeg/flow" / changed.name).read_bytes())
        for name in names:
            self.assertEqual((OUT/"dist"/name).read_bytes()[:4],b"\x7fELF")


if __name__ == "__main__":
    unittest.main()
