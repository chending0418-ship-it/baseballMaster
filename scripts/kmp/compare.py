#!/usr/bin/env python3
"""Compare results from the two Swift test hosts and Android ART, not emulator screenshots."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-ab"
FIXTURE = ROOT / "contracts/scoring-ab/pilot.json"


def require(value, message):
    if not value:
        raise ValueError(message)


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def check_build_inputs():
    lines = (OUT / "all.sha256").read_text().splitlines()
    files = {}
    for line in lines:
        fingerprint, path = line.split(maxsplit=1)
        require(path not in files, f"Duplicate build input: {path}")
        require(digest(ROOT / path) == fingerprint, f"Rebuild after changing {path}")
        files[path] = fingerprint
    sources = ROOT / "shared/scoring-engine/src/commonMain"
    required = [FIXTURE, OUT / "libs/scoring-engine-jvm.jar", *sources.rglob("*.kt")]
    for target in ("ios-arm64", "ios-arm64-simulator"):
        required.append(OUT / "XCFrameworks/release/ScoringKit.xcframework" / target /
                        "ScoringKit.framework/ScoringKit")
    for path in required:
        require(path.relative_to(ROOT).as_posix() in files, f"Missing build fingerprint: {path}")


def read_apple(device, cases):
    folder = OUT / "apple"
    text = (folder / f"{device}.log").read_text(errors="replace")
    require("** TEST SUCCEEDED **" in text, f"{device} XCTest did not pass")
    require(any(int(n) >= 5 for n in re.findall(r"Executed (\d+) tests, with 0 failures", text)),
            f"{device} incomplete Swift probe")
    require("KMP_APPLE arc n=100 " in text, f"{device} ARC check missing")
    inputs = json.loads((folder / f"{device}-inputs.json").read_text())
    require(FIXTURE.relative_to(ROOT).as_posix() in inputs, f"{device} missing fixture fingerprint")
    require(any("ios-arm64-simulator" in name for name in inputs), f"{device} missing simulator slice")
    for name, expected in inputs.items():
        require(digest(ROOT / name) == expected, f"{device} input changed since test: {name}")
    rows = re.findall(r"KMP_APPLE stats (\w+) (\{[^\n]+\})", text)
    histories = re.findall(r"KMP_APPLE c02 (\[[^\n]+\])", text)
    require(len(histories) == 1, f"{device} missing or duplicate C02 trace")
    return collect(device, cases, rows, json.loads(histories[0]))


def read_android(android, cases):
    folder = android / "output/kmp-ab/android"
    xml = folder / "enabled/build/core/test-results/test"
    suites = [ET.parse(p).getroot() for p in xml.glob("TEST-*.xml")]
    counts = [sum(int(s.attrib[k]) for s in suites) for k in ("tests", "skipped", "failures", "errors")]
    require(counts[0] >= 45 and counts[1:] == [0, 0, 0], f"Android JVM tests incomplete: {counts}")
    require(any(s.attrib["name"].endswith(".ScoringProbeTest") and int(s.attrib["tests"]) > 0
                for s in suites), "Android JVM probe missing")
    print(f"Android JVM regression tests: {counts[0]} passed")
    status = (folder / "instrumentation.log").read_text()
    require("OK (1 test)" in status, "Android instrumentation did not pass")
    manifest = folder / "inputs.txt"
    fingerprints = {line.split()[0] for line in manifest.read_text().splitlines() if line.strip()}
    for source in (FIXTURE, OUT / "libs/scoring-engine-jvm.jar"):
        require(digest(source) in fingerprints, f"Android missing or different input: {source}")
    text = (folder / "device.log").read_text()
    rows = re.findall(r"BMScoringProbe: (\w+) (\{[^\n]+\})", text)
    stats = [(name, raw) for name, raw in rows if name != "C02"]
    steps = [json.loads(raw) for name, raw in rows if name == "C02"]
    return collect("android", cases, stats, steps)


def collect(name, cases, rows, steps):
    stats = {key: json.loads(raw) for key, raw in rows}
    require(len(rows) == len(stats) and set(stats) == set(cases), f"{name} missing or duplicate query")
    return {"stats": stats, "steps": steps}


def check(path, expected, actual):
    require(type(expected) is type(actual), f"{path} type mismatch: {expected!r} vs {actual!r}")
    if isinstance(expected, dict):
        require(set(expected) == set(actual), f"{path} fields differ: {set(expected) ^ set(actual)}")
        for key, value in expected.items():
            check(f"{path}.{key}", value, actual[key])
    elif isinstance(expected, list):
        require(len(expected) == len(actual), f"{path} length mismatch")
        for index, value in enumerate(expected):
            check(f"{path}[{index}]", value, actual[index])
    else:
        require(expected == actual, f"{path} expected {expected!r}, received {actual!r}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", default=ROOT, type=Path)
    args = parser.parse_args()
    check_build_inputs()
    pilot = json.loads(FIXTURE.read_bytes())
    cases = {row["name"]: row["expected"] for row in pilot["statsCases"]}
    require(len(cases) == 6 and len(pilot["steps"]) == 4, "Unexpected pilot scope")
    # The shared module may carry additional suites. Keep the original A+B
    # requirement and check the Native total against all JVM suites.
    native = (OUT / "native-tests.log").read_text()
    suites = {}
    for file in (OUT / "test-results/jvmTest").glob("TEST-*.xml"):
        suite = ET.parse(file).getroot()
        require(all(int(suite.attrib[key]) == 0 for key in ("skipped", "failures", "errors")), f"Failed JVM suite: {file}")
        suites[suite.attrib["name"].split("[")[0].split(".")[-1]] = int(suite.attrib["tests"])
    probe = "ScoringProbeTest"
    require(suites.get(probe, 0) >= 12, "JVM probe tests incomplete")
    require(f"{suites[probe]} tests from cc.baseballmaster.scoring.{probe}" in native, "Native probe tests incomplete")
    total = sum(suites.values())
    require(re.search(r"\[ +PASSED +\] " + str(total) + r" tests\.", native), "Native tests incomplete")
    print(f"Common tests: {total} on JVM and {total} on Native")
    expected = {"stats": cases, "steps": pilot["steps"]}
    results = {}
    for device in ("phone", "pad", "android"):
        data = read_android(args.android_root, cases) if device == "android" else read_apple(device, cases)
        check(device, expected, data)
        results[device] = data
        print(f"{device}: 6 queries and 4 states matched, including all player/base fields")
    report = {"pilotSHA256": digest(FIXTURE), "results": results}
    (OUT / "comparison.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, KeyError, ET.ParseError) as error:
        sys.exit(f"Comparison failed: {error}")
