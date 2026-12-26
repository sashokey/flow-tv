from pathlib import Path
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0,str(ROOT/"scripts"))
import localize
import validation
from validation import plist, record

OUT = Path(sys.argv.pop(1))
TAGS = set("en zh-Hans hi es fr bn pt id ru de ja".split())


class Translations(unittest.TestCase):
    def test_no_unkeyed_ui(self) -> None:
        self.assertFalse(localize.audit(ROOT))
        catalogs = {p.stem:localize.read_catalog(p) for p in (ROOT/"locales").glob("*.json")}
        localize.validate(catalogs)
        self.assertEqual(catalogs.keys(), TAGS)
        del catalogs["ja"]["stop"]
        with self.assertRaises(ValueError):
            localize.validate(catalogs)

    def test_mac_resources(self) -> None:
        app = OUT/"Flow TV.app/Contents"
        for folder in (app,app/"PlugIns/Play.appex/Contents"):
            bundles = list((folder/"Resources").glob("*.lproj"))
            found_tags = {p.stem for p in bundles}
            self.assertEqual(found_tags, TAGS)
            for bundle in bundles:
                strings = plist((bundle/"Localizable.strings").read_bytes())
                source = localize.read_catalog(ROOT/"locales"/(bundle.stem+".json"))
                self.assertNotIn("sender_response",strings)
                self.assertTrue(source.pop("sender_response"))
                expected = {k:v.replace("%1$s","%1$@") for k,v in source.items() if isinstance(v,str)}
                self.assertEqual(strings, expected)
                forms = plist((bundle/"Localizable.stringsdict").read_bytes())
                for key,value in validation.strings(source["devices_found"]).items():
                    self.assertEqual(record(record(forms["devices_found"])["count"])[key],value)

    def test_android_resources(self) -> None:
        report = subprocess.check_output(["aapt2","dump","badging",OUT/"FlowTV.apk"],text=True)
        locales = next(line for line in report.splitlines() if line.startswith("locales:"))
        effective = {localize.resolve(item.strip("'")) for item in locales.split()[1:]}
        self.assertEqual(effective,TAGS)
        table = subprocess.check_output(["aapt2","dump","resources",OUT/"FlowTV.apk"],text=True)
        sender = table.split(" string/sender_response\n")
        self.assertEqual(len(sender),2)
        entries = sender[1].split("\n    resource ",1)[0].splitlines()
        messages: list[str] = []
        for tag in TAGS:
            rows = localize.read_catalog(ROOT/"locales"/(tag+".json"))
            locale = {"en":"","zh-Hans":"b+zh+Hans","id":"in"}.get(tag,tag)
            message = validation.text(rows["sender_response"])
            messages.append(f'({locale}) "{message}"')
            xml = OUT/"android/res"/localize.ANDROID.get(tag,"values-"+tag)/"strings.xml"
            data = ET.parse(xml)
            keys = {elem.get("name") for elem in data.getroot()}
            self.assertEqual(keys, rows.keys())
            for key, value in rows.items():
                if isinstance(value,str):
                    self.assertEqual(data.findtext(f"string[@name='{key}']"),localize.android_text(value))
                    self.assertIn("string/"+key,table)
            self.assertIn(rows["finder_play_on_tv"],table)
        packaged: list[str] = [row.strip() for row in entries]
        packaged.sort()
        messages.sort()
        self.assertEqual(packaged,messages)


if __name__ == "__main__":
    unittest.main()
