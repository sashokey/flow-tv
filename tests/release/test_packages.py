from pathlib import Path
import hashlib
import os
import plistlib
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

OUT = Path(sys.argv.pop(1)).resolve()
APP = OUT / "Flow TV.app"
ACTION = APP / "Contents/PlugIns/Play.appex"
APK = OUT / "FlowTV.apk"


def execute(*command: str | Path) -> bytes:
    result = subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,check=True)
    return result.stdout


def check_version(info: dict[str, str]) -> None:
    if (info["CFBundleVersion"],info["CFBundleShortVersionString"]) != ("1.7.1","1.7.1"):
        raise ValueError("version")


def check_identity(actual: str, expected: str) -> None:
    if not expected or actual.lower() != expected.lower():
        raise ValueError("identity")


class Packages(unittest.TestCase):
    def test_signed_app(self) -> None:
        for bundle in (APP, ACTION):
            self.assertTrue(bundle.is_dir())
            check_version(plistlib.loads((bundle/"Contents/Info.plist").read_bytes()))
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
        flags = plistlib.loads(blob)
        self.assertEqual(flags,{"com.apple.security.app-sandbox":True,
            "com.apple.security.files.user-selected.read-only":True})

    def test_signed_apk(self) -> None:
        self.assertTrue(APK.is_file())
        result = execute("apksigner","verify","--verbose","--print-certs",APK).decode()
        digest = re.search("certificate SHA-256 digest: ([0-9a-f]{64})", result)
        if digest is None:
            self.fail("Missing signing certificate digest")
        check_identity(digest[1], os.environ["FLOW_ANDROID_SHA256"])
        data = execute("aapt2","dump","badging",APK).decode()
        self.assertIn("name='local.flowtv.player' versionCode='10301' versionName='1.3.1'",data)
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
            check_version(dict(CFBundleVersion="1.1.1",CFBundleShortVersionString="1.7.1"))


if __name__ == "__main__":
    unittest.main()
