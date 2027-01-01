from pathlib import Path
import hashlib
import os
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from validation import plist

OUT = Path(sys.argv.pop(1)).resolve()
APP = OUT / "Flow TV.app"
ACTION = APP / "Contents/PlugIns/Play.appex"
APK = OUT / "FlowTV.apk"


def execute(*command: str | Path) -> bytes:
    result = subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,check=True)
    return result.stdout


def check_version(info: dict[str, object], expected: str) -> None:
    if (info["CFBundleVersion"],info["CFBundleShortVersionString"]) != (expected,expected):
        raise ValueError("version")


def check_identity(actual: str, expected: str) -> None:
    if not expected or actual.lower() != expected.lower():
        raise ValueError("identity")


class Packages(unittest.TestCase):
    def test_signed_app(self) -> None:
        for bundle, version in ((APP,"1.15.1"), (ACTION,"1.13.1")):
            self.assertTrue(bundle.is_dir())
            check_version(plist((bundle/"Contents/Info.plist").read_bytes()),version)
            execute("codesign","--verify","--deep","--strict",bundle)
            with tempfile.TemporaryDirectory() as temp:
                prefix = str(Path(temp)/"cert")
                execute("codesign","-d","--extract-certificates="+prefix,bundle)
                raw = Path(prefix+"0").read_bytes()
                check_identity(hashlib.sha256(raw).hexdigest(),os.environ["FLOW_MAC_SHA256"])
            executable = bundle/"Contents/MacOS"/("FlowTV" if bundle==APP else "Play")
            links = execute("otool","-L",executable).decode().splitlines()[1:]
            self.assertTrue(links)
            for link in links:
                self.assertTrue(link.strip().startswith(("/System/Library/","/usr/lib/")),link)
            for marker in (b"/Users/",b"/opt/homebrew/",b"adb -s",b"ffprobe "):
                self.assertFalse(marker in executable.read_bytes())
        blob = execute("codesign","-d","--entitlements",":-",ACTION)
        flags = plist(blob)
        expected = {"com.apple.security.app-sandbox":True,
            "com.apple.security.files.user-selected.read-only":True}
        self.assertEqual(flags, expected)

    def test_signed_apk(self) -> None:
        self.assertTrue(APK.is_file())
        result = execute("apksigner","-J-enable-native-access=ALL-UNNAMED","-J-illegal-native-access=deny","verify","--verbose","--print-certs",APK).decode()
        digest = re.search("certificate SHA-256 digest: ([0-9a-f]{64})", result)
        if digest is None:
            self.fail("Missing signing certificate digest")
        check_identity(digest[1], os.environ["FLOW_ANDROID_SHA256"])
        data = execute("aapt2","dump","badging",APK).decode()
        self.assertIn("name='local.flowtv.player' versionCode='11101' versionName='1.11.1'",data)
        self.assertNotIn("application-debuggable",data)
        self.assertIn("leanback-launchable-activity:",data)
        with zipfile.ZipFile(APK) as archive:
            for marker in [b"android/util/Log;",b"local/flowtv/prototype",b"am start ",b"/Users/"]:
                self.assertFalse(marker in archive.read("classes.dex"))
            self.assertTrue(archive.testzip() is None)

    def test_negative_packages(self) -> None:
        with self.assertRaises(ValueError):
            check_identity("0"*64,"1"*64)
        with self.assertRaises(ValueError):
            check_version(dict(CFBundleVersion="1.1.1",CFBundleShortVersionString="1.8.1"),"1.13.2")
        with self.assertRaises(ValueError):
            check_version(dict(CFBundleVersion="1.13.2",CFBundleShortVersionString="1.13.2"),"1.13.1")


if __name__ == "__main__":
    unittest.main()
