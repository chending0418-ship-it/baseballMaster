#!/usr/bin/env python3
"""Certify the isolated pitch builds and export their native screenshots without resampling."""
import argparse
import base64
import json
from pathlib import Path
import re
import runpy
import struct
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-d"
CASES = ROOT / "contracts/pitches-d/cases.json"
COMMON = runpy.run_path(str(Path(__file__).with_name("compare-statistics.py")))
require, compare, suite_count, digest = (COMMON[n] for n in ("require", "compare", "suite_count", "digest"))
SCENES = {"ready", "decision", "wild", "review", "corrected", "next", "timing", "walkoff", "final", "reopened"}


def hashes(path, root):
    inputs = {}
    for line in path.read_text().splitlines():
        sha, file = line.split(maxsplit=1)
        location = root / file
        require(digest(location) == sha, "Build input changed: " + file)
        inputs[str(location)] = sha
    return inputs


def verify_shared():
    inventory = hashes(OUT / "pitches.sha256", ROOT)
    for path in (ROOT / "shared/scoring-engine/src").rglob("*.kt"):
        if not any(part.startswith("seasonPlay") for part in path.parts):
            require(str(path) in inventory, f"Missing KMP source {path}")
    require(str(CASES) in inventory, "Missing published examples")
    suites = suite_count(OUT / "test-results/jvmTest")
    native = (OUT / "native-tests.log").read_text()
    count = sum(suites.values())
    require(count >= 97 and re.search(r"\[\s*PASSED\s*\] " + str(count) + r" tests\.", native), "Test count mismatch")
    for suite, n in suites.items():
        name = suite.split("[")[0].split(".")[-1]
        require(re.search(rf"{n} tests? from cc\.baseballmaster\.scoring\.(?:rules\.)?{name}\b", native), f"No {name}")
    subprocess.run([sys.executable, str(ROOT / "scripts/validation/verify-pitch-parity.py"),
                    "--jvm", str(OUT / "test-results/jvmTest"), "--native", str(OUT / "native-tests.log"),
                    "--output", str(OUT / "parity.json")], check=True)
    return dict(suites=suites, testsPerRuntime=count,
                inputs={str(Path(k).relative_to(ROOT)): v for k, v in inventory.items()})


def builds(android):
    data = {}
    for stage, arch in (("inputs", "ios-arm64-simulator"), ("release-inputs", "ios-arm64")):
        values = json.loads((OUT / "apple" / (stage + ".json")).read_text())
        framework = OUT / f"XCFrameworks/release/ScoringKit.xcframework/{arch}/ScoringKit.framework/ScoringKit"
        for path, sha in values.items():
            require(digest(ROOT / path) == sha, "Changed Apple input " + path)
        require(digest(CASES) in values.values() and digest(framework) in values.values(), f"Different Apple {stage}")
        data[stage] = values
    require("** BUILD SUCCEEDED **" in (OUT / "apple/release.log").read_text(), "Incomplete device build")
    android_inputs = hashes(android / "android/inputs.txt", android.parents[1])
    require(digest(OUT / "libs/scoring-engine-jvm.jar") in android_inputs.values(), "JVM library mismatch")
    require(digest(CASES) in android_inputs.values(), "Android cases changed")
    data["android"] = {}
    for key, folder in (("enabled", android / "android/build"), ("default", android.parent / "cache/android/build")):
        for mode in ("debug", "release"):
            apk = folder / f"app/outputs/apk/{mode}/app-{mode}.apk"
            with zipfile.ZipFile(apk) as package:
                dex = [n for n in package.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
                enabled = any(b"Lcc/baseballmaster/scoring/PitchEngine;" in package.read(n) for n in dex)
                require(dex and enabled == (key == "enabled"), f"Unexpected engine in {apk}")
                require(all(Path(n).name not in {"series.json", "cases.json"} for n in package.namelist()),
                        f"Test data in {apk}")
            data["android"][key + "-" + mode] = dict(sha256=digest(apk), size=apk.stat().st_size, enabled=enabled)
    return data


def collect(folder, device, cases):
    if device == "android":
        log = (folder / "android/device.log").read_text()
        require("OK (1 test)" in (folder / "android/instrumentation.log").read_text(), "Android instrumentation")
    else:
        log = (folder / f"apple/{device}.log").read_text(errors="replace")
        require("** TEST EXECUTE SUCCEEDED **" in log and "Test Suite 'PitchLabScreens' passed" in log, device)
        require("Test Suite 'PitchLabNativeTests' passed" in log and "tests skipped" not in log, device)
        if device == "phone":
            require("Executed 52 tests, with 0 failures" in log, "Missing Swift baseline")
    observed = re.findall(r"BM_PITCH (\w+) (\{[^\n]*\})", log)
    require(len(observed) == len(cases), f"{device} missing or duplicate case")
    values = {name: json.loads(row) for name, row in observed}
    compare(device, cases, values)
    keys = SCENES | ({"timing-result", "undo"} if device == "android" else set())
    screens = []
    for key in sorted(keys):
        path = folder / "screens" / f"{device}-{key}.png"
        body = path.read_bytes()
        require(body.startswith(b"\x89PNG\r\n\x1a\n") and body[-8:-4] == b"IEND", str(path))
        width, height = struct.unpack(">II", body[16:24])
        require(min(width, height) >= 720, f"Low resolution {path}")
        screens.append(dict(file=path.name, scene=key, device=device, width=width, height=height, sha256=digest(path)))
    require(len({s["sha256"] for s in screens}) == len(screens), f"Duplicate {device} screenshot")
    return dict(results=values, screenshots=screens)


def export(devices, android):
    images = []
    with zipfile.ZipFile(OUT / "screenshots.zip", "w") as archive:
        for device, info in devices.items():
            for shot in info["screenshots"]:
                path = (android if device == "android" else OUT) / "screens" / shot["file"]
                require(digest(path) == shot["sha256"], f"Screenshot changed {path}")
                body = path.read_bytes()
                archive.writestr(shot["file"], body)
                images.append(dict(**shot, src="data:image/png;base64," + base64.b64encode(body).decode("ascii")))
    template = Path(__file__).with_name("pitch-gallery.html").read_text()
    (OUT / "screenshots.html").write_text(template.replace("__GALLERY_JSON__", json.dumps(images)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=ROOT)
    android = parser.parse_args().android_root.resolve() / "output/kmp-d"
    report = dict(common=verify_shared(), builds=builds(android), devices={})
    for name, path, expected_count in (("androidNative", "default-tests", 53),
                                       ("androidBridge", "build/core/test-results/test", 6)):
        counts = suite_count(android / "android" / path)
        require(sum(counts.values()) >= expected_count, f"Missing tests for {name}")
        report[name] = counts
    cases = {row["name"]: row["expected"] for row in json.loads(CASES.read_text())}
    require(len(cases) == 19, "Expected 19 independent cases")
    for device in ("phone", "pad", "android"):
        data = collect(android if device == "android" else OUT, device, cases)
        report["devices"][device] = data
        print(f"{device} matched {len(cases)} cases, {len(data['screenshots'])} native PNG files")
    (OUT / "comparison.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    export(report["devices"], android)


if __name__ == "__main__":
    main()
