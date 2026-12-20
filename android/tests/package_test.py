from pathlib import Path
import sys
import re
import subprocess
import unittest
import zipfile

OUT = Path(sys.argv.pop(1)).resolve()


class PlayerPackage(unittest.TestCase):
    def test_native_rate_selection(self) -> None:
        with zipfile.ZipFile(OUT / "FlowTV.apk") as apk:
            player = apk.read("lib/armeabi-v7a/libflowtv.so")
            dex = apk.read("classes.dex")
            self.assertTrue(b"matchDisplayRate\x00" in player)
            self.assertTrue(b"eglPresentationTimeANDROID\x00" in player)
            self.assertTrue(b"matchDisplayRate" in dex)
            self.assertTrue(b"preferredDisplayModeId" in dex)
            self.assertFalse(b"ffprobe" in dex)
            self.assertFalse(b"Screening;" in dex)

    def test_analysis_is_compile_only(self) -> None:
        with zipfile.ZipFile(OUT / "FlowTV.apk") as apk:
            for name in apk.namelist():
                self.assertNotIn("checkerframework", name)
                if name.endswith(".dex"):
                    self.assertNotIn(b"org/checkerframework/", apk.read(name))

    def test_buffering_is_a_compact_overlay(self) -> None:
        layout = "res/layout/buffering.xml"
        with zipfile.ZipFile(OUT / "FlowTV.apk") as apk:
            self.assertIn(layout, apk.namelist())
        xml = subprocess.check_output([OUT / "host/android-37.0/aapt2", "dump", "xmltree",
                                       OUT / "FlowTV.apk", "--file", layout], text=True)
        self.assertIn("E: ProgressBar", xml)
        self.assertNotIn("E: TextView", xml)
        for dimension in ("layout_width", "layout_height"):
            self.assertRegex(xml, rf"android:{dimension}\([^)]*\)=[1-9][0-9](?:\.0+)?dp")
        self.assertIn("android:contentDescription", xml)

    def test_mpv_options_registered(self) -> None:
        src = Path(__file__).resolve().parents[1] / "native/movie.h"
        header = src.read_text()
        options = {header[match.start(1):match.end(1)] for match in re.finditer(r'option\("([^"]+)"', header)}
        required = {"tls-verify","vo","framedrop","http-header-fields"}
        self.assertTrue(required <= options)
        config = (OUT / "native/mpv/config.h").read_text()
        for engine in ("LUA","JAVASCRIPT","CPLUGINS"):
            self.assertIn(f"#define HAVE_{engine} 0",config)
        with zipfile.ZipFile(OUT/"FlowTV.apk") as apk:
            mpv = apk.read("lib/armeabi-v7a/libmpv.so")
            self.assertEqual(mpv,(OUT/"dist/libmpv.so").read_bytes())
            names = options | {"time-pos","duration","container-fps","estimated-vf-fps","width","height","paused-for-cache"}
            missing = {name for name in names if name.encode()+b"\x00" not in mpv}
            self.assertFalse(missing, missing)
            self.assertNotIn("load-scripts",options)

    def test_references_disabled(self) -> None:
        with zipfile.ZipFile(OUT/"FlowTV.apk") as apk:
            player = apk.read("lib/armeabi-v7a/libflowtv.so")
            for name in [b"access-references",b"ordered-chapters"]:
                self.assertTrue(name+bytes([0]) in player,name)
        base = Path(__file__).resolve().parents[1]
        source = (base/"native/movie.h").read_text()
        for option in ("access-references","ordered-chapters"):
            self.assertIn('option("'+option+'","no")',source)

    def test_all_notices_packaged(self) -> None:
        folder = OUT / "notices"
        expected = {"assets/notices/" + p.relative_to(folder).as_posix():p for p in folder.rglob("*") if p.is_file()}
        self.assertIn("assets/notices/ndk/NOTICE.toolchain", expected)
        self.assertIn("assets/notices/osvp/CHANGES", expected)
        self.assertIn("assets/notices/ffmpeg/CHANGES", expected)
        with zipfile.ZipFile(OUT / "FlowTV.apk") as apk:
            names = {p for p in apk.namelist() if p.startswith("assets/notices/") and not p.endswith("/")}
            self.assertEqual(names, expected.keys())
            for name, path in expected.items():
                self.assertEqual(apk.read(name), path.read_bytes(), name)

    def test_native_libs(self) -> None:
        self.assertTrue((OUT/"FlowTV.apk").exists())
        with zipfile.ZipFile(OUT/"FlowTV.apk") as apk:
            names = set(apk.namelist())
            expected = {"lib/armeabi-v7a/lib"+name+".so"
                        for name in ["mpv","open_svpflow","svpflow1_vs","svpflow2_vs","flowtv"]}
            libraries = {name for name in names if name.endswith(".so")}
            self.assertEqual(libraries, expected)
            self.assertIn("assets/notices/osvp/CHANGES", names)
            for name in expected:
                data = apk.read(name)
                if name.endswith(("/libsvpflow1_vs.so", "/libsvpflow2_vs.so")):
                    self.assertTrue(data == (OUT / "dist" / Path(name).name).read_bytes())
                for marker in (b"/Users/",b"/private/var/folders/"):
                    self.assertFalse(marker in data, name)
            player = apk.read("lib/armeabi-v7a/libflowtv.so")
            for marker in [b"Java_local_flowtv_player_Player_play",b"osvp_get_frame",b"avio_open2",b"mpv_command",b"tls-verify"]:
                self.assertTrue(marker in player,marker)
            for marker in [b"__android_log_print",b"pixel-proof",b"atomicAdd",b"X-Flow-Run",b"probe-only",b"local_flowtv_prototype"]:
                self.assertFalse(marker in player,marker)

    def test_render_shader(self) -> None:
        self.assertTrue((OUT/"render/flow_shader.h").exists())
        shader = (OUT/"render/flow_shader.h").read_text()
        self.assertIn("texture(previous",shader)
        self.assertIn("texture(following",shader)
        self.assertIn("texture(adjacent",shader)
        self.assertIn("texture(coverage",shader)
        for marker in ["atomicAdd", "ASSESS", "@", "algorithm==", "probe", "buffer Proof"]:
            self.assertNotIn(marker,shader)


if __name__ == "__main__":
    unittest.main()
