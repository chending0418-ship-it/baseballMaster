#!/usr/bin/env python3
"""Verify the opt-in C builds, native outputs and original OS screenshots."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
from xml.etree import ElementTree
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-c"
AB = ROOT / "contracts/scoring-ab/pilot.json"
C = ROOT / "contracts/statistics-c"
DEVICE_KEYS = ("phone", "pad", "android")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def expected_cases():
    expected = {c["name"]: c["expected"] for c in json.loads(AB.read_text())["statsCases"]}
    # A whole tournament does not select any team. It has unique games but no team record.
    expected["cup"].update(wins=0, losses=0, ties=0, runs=0, allowed=0)
    legacy = json.loads((C / "legacy.json").read_text())
    saved = legacy["expected"]
    require(saved["games"] == 1, "Unexpected legacy reference")
    expected["legacy"] = {
        "ids": [legacy["request"]["games"][0]["source"]], "allowed": saved["runsAllowed"],
        **{k: saved[k] for k in ("wins", "losses", "ties", "runs")},
        "totals": {k: saved[k] for k in ("batting", "pitching", "fielding")},
    }
    require(len(expected) == 7, "Expected six cross-year cases and one archived season")
    return expected


def compare(path, expected, actual):
    require(type(actual) is type(expected), f"{path} has unexpected type")
    if isinstance(expected, dict):
        require(expected.keys() == actual.keys(), f"{path} different fields: {expected.keys() ^ actual.keys()}")
        for key, value in expected.items():
            compare(path + "." + key, value, actual[key])
    else:
        require(expected == actual, f"{path} expected {expected}, got {actual}")


def extract(device, log, expected):
    rows = re.findall(r"BM_SEASON (\w+) (\{[^\n]*\})", log)
    cases = {key: json.loads(value) for key, value in rows}
    require(len(cases) == len(rows) == len(expected), f"{device} missing or repeated cases")
    # Android includes derived rates as well. The frozen source contains the counts.
    total = cases["legacy"]["totals"]
    cases["legacy"]["totals"] = {k: total[k] for k in expected["legacy"]["totals"]}
    compare(device, expected, cases)
    return cases


def suite_count(folder):
    cases = {}
    for file in sorted(folder.glob("TEST-*.xml")):
        suite = ElementTree.parse(file).getroot()
        require(all(int(suite.attrib[k]) == 0 for k in ("skipped", "errors", "failures")), f"Failed test: {file.name}")
        cases[suite.attrib["name"]] = int(suite.attrib["tests"])
    return cases


def inspect_apks(android, check_default):
    records = {}
    roots = {"enabled": android / "android/build"}
    if check_default:
        roots["default"] = android.parent / "cache/android/build"
    for kind, root in roots.items():
        records[kind] = {}
        for flavor in ("debug", "release"):
            path = root / "app/outputs/apk" / flavor / f"app-{flavor}.apk"
            with ZipFile(path) as apk:
                dex = [s for s in apk.namelist() if re.fullmatch(r"classes\d*\.dex", s)]
                require(dex, f"No classes in {path}")
                engine = any(b"Lcc/baseballmaster/scoring/SeasonEngine;" in apk.read(s) for s in dex)
                require(engine == (kind == "enabled"), f"Unexpected engine linkage in {path}")
                require(not any(Path(s).name in {"season.json", "pilot.json", "legacy.json"} for s in apk.namelist()),
                        f"Test data in {path}")
            records[kind][flavor] = dict(bytes=path.stat().st_size, sha256=digest(path), seasonEngine=engine)
            print(f"{kind} {flavor}: {path.stat().st_size} bytes, engine={engine}, no fixture assets.")
    return records


def validate_builds(android):
    hashes = {}
    for line in (OUT / "stats.sha256").read_text().splitlines():
        sha, name = line.split(maxsplit=1)
        require(digest(ROOT / name) == sha, "Changed since KMP build: " + name)
        hashes[name] = sha
    arm = OUT / "XCFrameworks/release/ScoringKit.xcframework"
    binaries = [OUT / "libs/scoring-engine-jvm.jar", *(arm / d / "ScoringKit.framework/ScoringKit"
                for d in ("ios-arm64", "ios-arm64-simulator"))]
    shared = [AB, C / "season.json", C / "legacy.json"]
    for path in shared + binaries + list((ROOT / "shared/scoring-engine/src").rglob("*.kt")):
        require(str(path.relative_to(ROOT)) in hashes, f"Missing common build input: {path}")
    ios = json.loads((OUT / "apple/inputs.json").read_text())
    for path, sha in ios.items():
        require(digest(ROOT / path) == sha, "Changed since iOS build: " + path)
    droid = set()
    android_root = android.parents[1]
    for line in (android / "android/inputs.txt").read_text().splitlines():
        sha, path = line.split(maxsplit=1)
        droid.add(sha)
        local = Path(path)
        if local.is_relative_to(android_root) and local.suffix in {".kt", ".kts", ".sh"}:
            relative = local.relative_to(android_root)
            require(digest(local) == sha, f"Android source changed since test: {relative}")
            require(digest(ROOT / relative) == sha, f"Android source differs across worktrees: {relative}")
    for module in ("app", "core"):
        for source in (ROOT / f"android/{module}/src").glob("statisticsC*/**/*.kt"):
            require(digest(source) in droid, f"Missing tested source: {source.name}")
    for path in [*shared, binaries[0]]:
        require(digest(path) in droid, "Android used another version of " + path.name)
    for path in [C / "season.json", C / "legacy.json", binaries[2]]:
        require(digest(path) in ios.values(), "iOS used another version of " + path.name)
    return hashes


def screenshots(folder, device):
    images = {}
    for file in sorted((folder / "screens").glob(device + "-*.png")):
        key = file.stem[len(device)+1:]
        if key == "failure":
            continue
        body = file.read_bytes()
        require(body.startswith(b"\x89PNG\r\n\x1a\n") and body[-8:-4] == b"IEND", f"Bad PNG {file}")
        w, h = struct.unpack(">II", body[16:24])
        require(min(w, h) >= 720, f"Unexpected screenshot size: {file}")
        images[key] = dict(file=file.name, width=w, height=h, sha256=digest(file))
    needed = {"cup", "filter", "player", "missing", "empty", "teams"}
    needed |= {"standings", "contacts", "classic"} if device == "android" else {"tournament", "analysis"}
    if device == "phone":
        needed.add("lineup")
    require(needed == images.keys(), f"{device} unexpected screenshot set: {needed ^ images.keys()}")
    require(len({i["sha256"] for i in images.values()}) == len(images), f"{device} duplicate screenshot")
    return images


def gallery(devices, android, before):
    images = []
    for device, record in devices.items():
        for key, meta in record["screenshots"].items():
            path = (android if device == "android" else OUT) / "screens" / meta["file"]
            require(digest(path) == meta["sha256"], f"Screenshot changed: {path}")
            data = base64.b64encode(path.read_bytes()).decode("ascii")
            scene = "tournament" if key == "standings" else key
            images.append(dict(**meta, device=device, scene=scene, src="data:image/png;base64," + data))
        if before:
            # Optional earlier screenshots are comparison material, never part
            # of the native checks above or the count of the current build.
            previous = before / (device + "-cup.png")
            body = previous.read_bytes()
            meta = record["screenshots"]["cup"]
            size = struct.unpack(">II", body[16:24])
            require(body.startswith(b"\x89PNG\r\n\x1a\n") and body[-8:-4] == b"IEND"
                    and size == (meta["width"], meta["height"]), f"Invalid previous screenshot: {previous}")
            require(digest(previous) != meta["sha256"], f"Repeated screenshot: {previous}")
            images.append(dict(file="before-" + previous.name, width=size[0], height=size[1],
                               device=device, scene="before", sha256=digest(previous),
                               src="data:image/png;base64," + base64.b64encode(body).decode("ascii")))
    template = Path(__file__).with_name("season-gallery.html").read_text()
    (OUT / "screenshots.html").write_text(template.replace("__GALLERY_JSON__", json.dumps(images)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=ROOT)
    parser.add_argument("--before", type=Path, help="Also show a prior set of unmodified *-cup.png screenshots")
    parser.add_argument("--check-default", action="store_true", help="Check ordinary Android builds alongside C")
    args = parser.parse_args()
    android = args.android_root.resolve() / "output/kmp-c"
    hashes = validate_builds(android)
    jvm = suite_count(OUT / "test-results/jvmTest")
    native = (OUT / "native-tests.log").read_text()
    total = sum(jvm.values())
    require(total >= 35 and re.search(r"\[ +PASSED +\] " + str(total) + r" tests\.", native), "Incomplete common tests")
    for suite, count in jvm.items():
        name = suite.split("[")[0].split(".")[-1]
        require(f"{count} tests from cc.baseballmaster.scoring.{name}" in native, f"Missing Native suite {name}")
    droid = suite_count(android / "android/build/core/test-results/test")
    require(sum(droid.values()) >= 8 and any("SeasonScopeTest" in name and n >= 6 for name, n in droid.items()),
            "Missing Android season tests")
    print(f"Common {total} JVM + {total} Native. Android {sum(droid.values())} JVM.")
    report = dict(build=hashes, common=jvm, androidJvm=droid, devices={})
    report["androidBuilds"] = inspect_apks(android, args.check_default)
    expected = expected_cases()
    for device in DEVICE_KEYS:
        if device == "android":
            folder = android
            status = (folder / "android/instrumentation.log").read_text()
            require(re.search(r"OK \(\d+ tests?\)", status), "Failed Android instrumentation")
            log = (folder / "android/device.log").read_text()
        else:
            folder = OUT
            log = (OUT / "apple" / (device + ".log")).read_text(errors="replace")
            require(re.search(r"\*\* TEST(?: EXECUTE)? SUCCEEDED \*\*", log), "Failed " + device)
            require(any(int(n) >= 8 for n in re.findall(r"Executed (\d+) tests, with 0 failures", log)),
                    f"Missing Swift checks for {device}")
            require("testNativeScreensAndFallback" in log, "Missing native UI test for " + device)
        data = extract(device, log, expected)
        images = screenshots(folder, device)
        report["devices"][device] = dict(cases=data, screenshots=images)
        print(f"{device}: 6 queries + 35 legacy values match. {len(images)} screenshots.")
    (OUT / "comparison.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    gallery(report["devices"], android, args.before)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, KeyError, ElementTree.ParseError) as issue:
        sys.exit(f"Verification failed: {issue}")
