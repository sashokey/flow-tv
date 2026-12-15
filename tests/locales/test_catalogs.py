import copy
import importlib.util
import json
from pathlib import Path
import plistlib
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
TAGS = set("en zh-Hans hi es fr bn pt id ru de ja".split())


class Catalogs(unittest.TestCase):
    def setUp(self):
        path = ROOT / "scripts/localize.py"
        self.assertTrue(path.exists(), "Localization generator missing")
        spec = importlib.util.spec_from_file_location("localize", path)
        self.generator = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.generator)
        self.catalogs = {p.stem: json.loads(p.read_text()) for p in (ROOT / "locales").glob("*.json")}

    def test_eleven_catalogs(self):
        self.assertEqual(set(self.catalogs), TAGS)
        required = set("app_name finder_play_on_tv pair_enter_code pair_failed local_network_usage source_invalid play pause seek_forward seek_back stop buffering".split())
        for catalog in self.catalogs.values():
            self.assertEqual(catalog.keys(), self.catalogs["en"].keys())
            self.assertTrue(required <= catalog.keys())
        self.generator.validate(self.catalogs)
        for invalid in [None, "", "TODO", self.catalogs["en"]["source_invalid"]]:
            bad = copy.deepcopy(self.catalogs)
            if invalid is None:
                del bad["es"]["source_invalid"]
            else:
                bad["es"]["source_invalid"] = invalid
            with self.assertRaises(ValueError):
                self.generator.validate(bad)

    def test_no_inline_copy(self):
        for raw in ['Toast.makeText(ctx, "Failed", 0)', 'action.title = @"Play on TV";',
                    '<key>CFBundleDisplayName</key><string>Play on TV</string>', 'label.setText("Play");']:
            self.assertTrue(self.generator.inline_copy(raw), raw)
        self.assertEqual(self.generator.audit(ROOT), [])

    def test_parameters_and_plurals(self):
        bad = copy.deepcopy(self.catalogs)
        bad["ru"]["paired_with"] = "ТВ"
        with self.assertRaises(ValueError):
            self.generator.validate(bad)
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            self.generator.generate(out)
            for tag, catalog in self.catalogs.items():
                for target in ["app", "action"]:
                    bundle = out / "mac" / target / (tag + ".lproj")
                    info = plistlib.loads((bundle / "InfoPlist.strings").read_bytes())
                    name = "app_name" if target == "app" else "finder_play_on_tv"
                    self.assertEqual(info["CFBundleDisplayName"], catalog[name])
                    messages = plistlib.loads((bundle / "Localizable.strings").read_bytes())
                    self.assertIn("%1$@", messages["paired_with"])
                    forms = plistlib.loads((bundle / "Localizable.stringsdict").read_bytes())
                    self.assertIn("other", forms["devices_found"]["count"])
            tree = ET.parse(out / "android/res/values-ru/strings.xml")
            self.assertEqual({e.get("quantity") for e in tree.findall("plurals/item")}, {"one","few","many","other"})
            self.assertIn("%1$s", tree.find("string[@name='paired_with']").text)

    def test_locale_resolution(self):
        for requested, wanted in [("zh-CN","zh-Hans"), ("zh-Hans-SG","zh-Hans"),
                                  ("ru-RU","ru"), ("in_ID","id"), ("pt-BR","pt"), ("xx","en")]:
            self.assertEqual(self.generator.resolve(requested), wanted)

    def test_setup_errors(self):
        for catalog in self.catalogs.values():
            for kind in ("remote_failed", "player_unreachable"):
                self.assertIn(kind, catalog.keys())
                self.assertNotEqual(catalog[kind], catalog["no_tv"])
