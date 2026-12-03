#!/usr/bin/env python3
"""Validate Japanese string units, printf argument types, and optional Xcode extraction."""
import argparse
import json
import re
from collections import Counter
from pathlib import Path

APP = Path(__file__).resolve().parents[2] / "BaseballMaster"
ARGUMENT = re.compile(r"%(?:(\d+)\$)?[-+ #0]*\d*(?:\.\d+)?((?:hh|ll|[hlzjtL])?[@diuoxXfFeEgGaAcCsSp])")
HAN = re.compile(r"[\u3400-\u9fff]")


def arguments(text):
    text = text.replace("%%", "")
    return Counter((int(m[1]) if m[1] else i, m[2]) for i, m in enumerate(ARGUMENT.finditer(text), 1))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stringsdata-directory", type=Path, help="The target's Objects-normal/arm64 directory")
    options = parser.parse_args()
    issues = []
    entries = json.loads((APP / "Localizable.xcstrings").read_text())["strings"]
    for key, item in entries.items():
        unit = item.get("localizations", {}).get("ja", {}).get("stringUnit", {})
        value = unit.get("value", "")
        if unit.get("state") != "translated" or not value.strip() or arguments(key) != arguments(value):
            issues.append(key)
    if options.stringsdata_directory:
        files = sorted(options.stringsdata_directory.glob("*.stringsdata"))
        if not files:
            parser.error("no .stringsdata files under the supplied directory")
        for file in files:
            tables = json.loads(file.read_text()).get("tables", {})
            for entry in tables.get("Localizable", []):
                if HAN.search(entry["key"]) and entry["key"] not in entries:
                    issues.append(f"{file.stem}: {entry['key']}")
    if issues:
        raise SystemExit("\n".join(sorted(set(issues))))
    print(f"{len(entries)} Japanese strings validated")


if __name__ == "__main__":
    main()
