from pathlib import Path
import json
import plistlib
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0,str(ROOT/"scripts"))
import localize

OUT = Path(sys.argv.pop(1))
TAGS = set("en zh-Hans hi es fr bn pt id ru de ja".split())


class Translations(unittest.TestCase):
    def test_no_unkeyed_ui(self) -> None:
        self.assertEqual(localize.audit(ROOT),[])
        catalogs = {p.stem:json.loads(p.read_bytes()) for p in (ROOT/"locales").glob("*.json")}
        localize.validate(catalogs)
        self.assertEqual(set(catalogs),TAGS)
        del catalogs["ja"]["stop"]
        with self.assertRaises(ValueError):
            localize.validate(catalogs)

    def test_mac_resources(self) -> None:
        app = OUT/"Flow TV.app/Contents"
        for folder in (app,app/"PlugIns/Play.appex/Contents"):
            bundles = list((folder/"Resources").glob("*.lproj"))
            self.assertEqual({p.stem for p in bundles},TAGS)
            for bundle in bundles:
                strings = plistlib.loads((bundle/"Localizable.strings").read_bytes())
                source = json.loads((ROOT/"locales"/(bundle.stem+".json")).read_bytes())
                self.assertEqual(strings,{k:v.replace("%1$s","%1$@") for k,v in source.items() if isinstance(v,str)})
                forms = plistlib.loads((bundle/"Localizable.stringsdict").read_bytes())
                for key,value in source["devices_found"].items():
                    self.assertEqual(forms["devices_found"]["count"][key],value)

    def test_android_resources(self) -> None:
        report = subprocess.check_output(["aapt2","dump","badging",OUT/"FlowTV.apk"],text=True)
        locales = next(line for line in report.splitlines() if line.startswith("locales:"))
        effective = {localize.resolve(item.strip("'")) for item in locales.split()[1:]}
        self.assertEqual(effective,TAGS)
        table = subprocess.check_output(["aapt2","dump","resources",OUT/"FlowTV.apk"],text=True)
        for tag in TAGS:
            rows = json.loads((ROOT/"locales"/(tag+".json")).read_bytes())
            xml = OUT/"android/res"/localize.ANDROID.get(tag,"values-"+tag)/"strings.xml"
            data = ET.parse(xml)
            self.assertEqual({elem.get("name") for elem in data.getroot()},set(rows))
            for key, value in rows.items():
                if isinstance(value,str):
                    self.assertEqual(data.findtext(f"string[@name='{key}']"),localize.android_text(value))
                    self.assertIn("string/"+key,table)
            self.assertIn(rows["finder_play_on_tv"],table)


if __name__ == "__main__":
    unittest.main()
