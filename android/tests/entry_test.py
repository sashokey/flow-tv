from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
A = "{http://schemas.android.com/apk/res/android}"


class Entry(unittest.TestCase):
    def test_only_remote_entry_is_privileged(self) -> None:
        manifest = ROOT / "AndroidManifest.xml"
        self.assertTrue(manifest.exists())
        root = ET.parse(manifest)
        mapping = {e.get(A+"name"): e for e in root.findall("application/activity")}
        expected = {".Player", ".RemoteEntry", ".LocalEntry"}
        self.assertEqual(mapping.keys(), expected)
        self.assertEqual(mapping[".Player"].get(A+"exported"), "false")
        self.assertIsNone(mapping[".LocalEntry"].get(A+"permission"))
        self.assertIsNone(mapping[".Player"].get(A+"permission"))
        self.assertEqual(mapping[".RemoteEntry"].get(A+"permission"), "android.permission.TV_VIRTUAL_REMOTE_CONTROLLER")
        for activity in [".RemoteEntry", ".LocalEntry"]:
            self.assertEqual(mapping[activity].get(A+"exported"), "true")
        data = mapping[".RemoteEntry"].findall("intent-filter/data")
        self.assertEqual(len(data), 1)
        route = {A+"scheme":"flowtv", A+"host":"play", A+"path":"/v1"}
        self.assertEqual(data[0].attrib, route)
        schemes = {d.get(A+"scheme") for d in mapping[".LocalEntry"].iter("data")}
        expected_schemes = {"content"}
        self.assertEqual(schemes, expected_schemes)
        self.assertIsNone(root.find("application/activity-alias"))


if __name__ == "__main__":
    unittest.main()
