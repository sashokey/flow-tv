from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from validation import plist, record, text

APP = Path(sys.argv.pop(1)) / "Flow TV.app" / "Contents"


class Bundle(unittest.TestCase):
    def test_sender_launches_without_a_dock_tile(self) -> None:
        info = plist((APP / "Info.plist").read_bytes())
        self.assertIs(info.get("LSUIElement"), True)
        self.assertFalse(info.get("LSBackgroundOnly"))

    def test_signed_bundle_layout(self) -> None:
        self.assertTrue((APP / "MacOS/FlowTV").is_file())
        info = plist((APP / "Info.plist").read_bytes())
        self.assertEqual(info["CFBundleIdentifier"], "local.flowtv.sender")
        self.assertEqual(info["CFBundleShortVersionString"], "1.10.2")
        self.assertEqual(info["CFBundleVersion"], "1.10.2")
        services = ["_androidtvremote2._tcp"]
        self.assertEqual(info["NSBonjourServices"], services)
        folders = list((APP/"Resources").glob("*.lproj"))
        self.assertEqual(len(folders), 11)
        for folder in folders:
            data = plist((folder/"InfoPlist.strings").read_bytes())
            self.assertTrue(data["NSLocalNetworkUsageDescription"])
        self.assertTrue((APP/"_CodeSignature/CodeResources").is_file())


    def test_toolchain_materials(self) -> None:
        folder = APP / "Resources/notices/go"
        self.assertGreater((folder / "LICENSE").stat().st_size, 1000)
        for package in ("crypto", "net", "sys", "text"):
            self.assertTrue((folder / "src/vendor/golang.org/x" / package / "LICENSE").is_file())
        seal = record(plist((APP / "_CodeSignature/CodeResources").read_bytes())["files2"])
        for path in folder.rglob("LICENSE"):
            self.assertIn(path.relative_to(APP).as_posix(), seal)

    def test_app_icon(self) -> None:
        info = plist((APP / "Info.plist").read_bytes())
        self.assertEqual(info.get("CFBundleIconFile"), "FlowTV.icns")
        icon = APP / "Resources" / text(info["CFBundleIconFile"])
        self.assertTrue(icon.is_file())
        with tempfile.TemporaryDirectory() as temp:
            images = Path(temp) / "FlowTV.iconset"
            subprocess.run(["/usr/bin/iconutil", "-c", "iconset", "-o", images, icon], check=True)
            for points in (16, 32, 128, 256, 512):
                for scale, suffix in ((1, ""), (2, "@2x")):
                    png = images / f"icon_{points}x{points}{suffix}.png"
                    with self.subTest(file=png.name):
                        header = png.read_bytes()[:24]
                        self.assertEqual(header[:8], bytes.fromhex("89504e470d0a1a0a"))
                        self.assertEqual(header[16:], struct.pack(">II", points * scale, points * scale))

    def test_action(self) -> None:
        action = APP/"PlugIns/Play.appex/Contents"
        self.assertTrue((action/"MacOS/Play").is_file())
        info = plist((action/"Info.plist").read_bytes())
        self.assertEqual(info["CFBundleIdentifier"],"local.flowtv.sender.play")
        self.assertEqual(info["CFBundleShortVersionString"], "1.10.2")
        self.assertEqual(info["CFBundleVersion"], "1.10.2")
        extension = record(info["NSExtension"])
        self.assertEqual(extension["NSExtensionPointIdentifier"],"com.apple.services")
        self.assertIs(record(extension["NSExtensionAttributes"])["NSExtensionServiceAllowsFinderPreviewItem"], True)
        folders = list((action/"Resources").glob("*.lproj"))
        self.assertEqual(len(folders),11)
        for folder in folders:
            data = plist((folder/"InfoPlist.strings").read_bytes())
            self.assertTrue(data["CFBundleDisplayName"])


if __name__ == "__main__":
    unittest.main()
