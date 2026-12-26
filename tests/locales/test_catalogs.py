import copy
import sys
from pathlib import Path
import tempfile
import unittest
from typing import override
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import localize
from validation import plist, record, strings

TAGS = set("en zh-Hans hi es fr bn pt id ru de ja".split())


class Catalogs(unittest.TestCase):
    @override
    def setUp(self) -> None:
        self.catalogs: dict[str, localize.Catalog] = {p.stem: localize.read_catalog(p) for p in (ROOT / "locales").glob("*.json")}

    def test_eleven_catalogs(self) -> None:
        self.assertEqual(self.catalogs.keys(), TAGS)
        required = set("app_name finder_play_on_tv pair_enter_code pair_failed local_network_usage source_invalid play pause seek_forward seek_back stop buffering".split())
        for catalog in self.catalogs.values():
            self.assertEqual(catalog.keys(), self.catalogs["en"].keys())
            self.assertTrue(required <= catalog.keys())
        localize.validate(self.catalogs)
        for invalid in [None, "", "TODO", self.catalogs["en"]["source_invalid"]]:
            bad = copy.deepcopy(self.catalogs)
            if invalid is None:
                del bad["es"]["source_invalid"]
            else:
                bad["es"]["source_invalid"] = invalid
            with self.assertRaises(ValueError):
                localize.validate(bad)

    def test_no_inline_copy(self) -> None:
        for raw in ['Toast.makeText(ctx, "Failed", 0)', 'action.title = @"Play on TV";',
                    '<key>CFBundleDisplayName</key><string>Play on TV</string>', 'label.setText("Play");']:
            self.assertTrue(localize.inline_copy(raw), raw)
        self.assertFalse(localize.audit(ROOT))

    def test_parameters_and_plurals(self) -> None:
        bad = copy.deepcopy(self.catalogs)
        bad["ru"]["paired_with"] = "ТВ"
        with self.assertRaises(ValueError):
            localize.validate(bad)
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            localize.generate(out)
            for tag, catalog in self.catalogs.items():
                for target in ["app", "action"]:
                    bundle = out / "mac" / target / (tag + ".lproj")
                    info = plist((bundle / "InfoPlist.strings").read_bytes())
                    name = "app_name" if target == "app" else "finder_play_on_tv"
                    self.assertEqual(info["CFBundleDisplayName"], catalog[name])
                    messages = strings(plist((bundle / "Localizable.strings").read_bytes()))
                    self.assertIn("%1$@", messages["paired_with"])
                    forms = plist((bundle / "Localizable.stringsdict").read_bytes())
                    self.assertIn("other", record(record(forms["devices_found"])["count"]))
            tree = ET.parse(out / "android/res/values-ru/strings.xml")
            quantities = {e.get("quantity") for e in tree.findall("plurals/item")}
            expected = {"one","few","many","other"}
            self.assertEqual(quantities, expected)
            self.assertIn("%1$s", tree.findtext("string[@name='paired_with']") or "")

    def test_locale_resolution(self) -> None:
        for requested, wanted in [("zh-CN","zh-Hans"), ("zh-Hans-SG","zh-Hans"),
                                  ("ru-RU","ru"), ("in_ID","id"), ("pt-BR","pt"), ("xx","en")]:
            self.assertEqual(localize.resolve(requested), wanted)

    def test_setup_errors(self) -> None:
        for catalog in self.catalogs.values():
            for kind in ("remote_failed", "player_unreachable", "connection_failed", "pair_required"):
                self.assertIn(kind, catalog.keys())
                self.assertNotEqual(catalog[kind], catalog["no_tv"])
                self.assertNotEqual(catalog[kind], catalog["pair_failed"])
            self.assertNotEqual(catalog["pair_required"], catalog["connection_failed"])

    def test_video_startup(self) -> None:
        for catalog in self.catalogs.values():
            self.assertNotEqual(catalog["sender_response"],catalog["playback_failed"])
            phases = ("finding_tv", "connecting_tv", "preparing_video", "opening_player",
                      "tv_connected", "sending_video", "waiting_frame", "waiting_progress")
            self.assertEqual(len({str(catalog[key]) for key in phases if key in catalog}), len(phases))
