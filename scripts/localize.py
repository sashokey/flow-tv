import argparse
import json
from pathlib import Path
import plistlib
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
LANGUAGES = "en zh-Hans hi es fr bn pt id ru de ja".split()
ANDROID = {"en": "values", "zh-Hans": "values-b+zh+Hans", "id": "values-in"}
FIELDS = {"paired_with": "%1$s", "devices_found": "%1$d"}


def resolve(tag):
    language = tag.lower().replace("_", "-").split("-")[0]
    mapped = {"in": "id", "zh": "zh-Hans"}.get(language, language)
    return mapped if mapped in LANGUAGES else "en"


def quantities(tag):
    if tag == "ru":
        return {"one", "few", "many", "other"}
    if tag in {"zh-Hans", "id", "ja"}:
        return {"other"}
    return {"one", "other"}


def validate_text(key, value):
    if not isinstance(value, str) or not value.strip() or value == key:
        raise ValueError(key)
    if value.upper() in {"TODO", "TBD"} or "\ufffd" in value:
        raise ValueError(key)
    parameter = FIELDS.get(key, "")
    if parameter and value.count(parameter) != 1:
        raise ValueError(key)
    if "%" in value.replace(parameter, ""):
        raise ValueError(key)


def validate(catalogs):
    if set(catalogs) != set(LANGUAGES):
        raise ValueError("languages")
    english = catalogs["en"]
    for tag, catalog in catalogs.items():
        if catalog.keys() != english.keys():
            raise ValueError(tag)
        for key, value in catalog.items():
            if not re.fullmatch("[a-z][a-z0-9_]*", key):
                raise ValueError(key)
            if tag != "en" and key != "app_name" and value == english[key]:
                raise ValueError((tag, key))
            if key == "devices_found":
                if not isinstance(value, dict) or set(value) != quantities(tag):
                    raise ValueError((tag, key))
                for form in value.values():
                    validate_text(key, form)
            else:
                validate_text(key, value)


def inline_copy(source):
    patterns = [
        r'Toast\.makeText\([^,]*,\s*"',
        r'(?:setText|setTitle|setHint|setContentDescription|setMessage|setAccessibilityLabel)\s*[(\:]\s*@?"',
        r'\.(?:title|messageText|informativeText|stringValue|accessibilityLabel)\s*=\s*@?"[^"]+',
        r'android:(?:text|label|hint|contentDescription)="(?!@string/|\?)',
        r'<key>(?:CFBundleDisplayName|NSLocalNetworkUsageDescription|NSMenuItem)</key>\s*<string>(?!\$\(|\{\{)',
    ]
    return any(re.search(pattern, source) for pattern in patterns)


def audit(root):
    paths = (path for tree in ["mac", "android"] for path in (root / tree).rglob("*")
             if "tests" not in path.parts and path.suffix in {".m", ".java", ".go", ".plist", ".xml", ".cpp", ".h"})
    return sorted(str(p.relative_to(root)) for p in paths if inline_copy(p.read_text()))


def android_text(value):
    return value.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"')


def android(out, tag, catalog):
    folder = out / "android/res" / ANDROID.get(tag, "values-" + tag)
    folder.mkdir(parents=True, exist_ok=True)
    root = ET.Element("resources")
    for key, value in catalog.items():
        if isinstance(value, dict):
            plurals = ET.SubElement(root, "plurals", name=key)
            for form, item in value.items():
                ET.SubElement(plurals, "item", quantity=form).text = android_text(item)
        else:
            ET.SubElement(root, "string", name=key).text = android_text(value)
    ET.indent(root)
    ET.ElementTree(root).write(folder / "strings.xml", encoding="utf-8", xml_declaration=True)


def apple(out, tag, catalog, target):
    folder = out / "mac" / target / (tag + ".lproj")
    folder.mkdir(parents=True, exist_ok=True)
    strings = {key: value.replace("%1$s", "%1$@") for key, value in catalog.items() if isinstance(value, str)}
    title = strings["app_name" if target == "app" else "finder_play_on_tv"]
    info = dict(CFBundleDisplayName=title, CFBundleName=title,
                NSLocalNetworkUsageDescription=strings["local_network_usage"])
    plurals = {"devices_found": {
        "NSStringLocalizedFormatKey": "%#@count@",
        "count": {"NSStringFormatSpecTypeKey": "NSStringPluralRuleType",
                  "NSStringFormatValueTypeKey": "d", **catalog["devices_found"]}}}
    for name, data in [("InfoPlist.strings", info), ("Localizable.strings", strings),
                       ("Localizable.stringsdict", plurals)]:
        (folder / name).write_bytes(plistlib.dumps(data, fmt=plistlib.FMT_BINARY))


def generate(out):
    catalogs = {p.stem: json.loads(p.read_bytes()) for p in (ROOT / "locales").glob("*.json")}
    validate(catalogs)
    unkeyed = audit(ROOT)
    if unkeyed:
        raise ValueError(unkeyed)
    for tag, catalog in catalogs.items():
        android(out, tag, catalog)
        for target in ["app", "action"]:
            apple(out, tag, catalog, target)
    names = [f'    {key.title().replace("_", "")} Key = "{key}"' for key in catalogs["en"]]
    (out / "mac/keys.go").write_text("package platform\n\nconst (\n" + "\n".join(names) + "\n)\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, required=True)
    generate(parser.parse_args().out)
