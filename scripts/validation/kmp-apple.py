#!/usr/bin/env python3
"""Opt-in A+B verification. No Xcode project edits, personal devices or uploads.

Build ScoringKit.xcframework first, then run this script. Use one stage at a
time to rerun a check. Logs and generated copies stay under output/kmp-ab/apple.
"""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import plistlib
import re
import shutil
import subprocess
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-ab/apple"
KIT = OUT.parent / "XCFrameworks/release/ScoringKit.xcframework"
STAGES = ("base", "baseline-launch", "linked", "phone", "pad")
MODELS = {"phone": "iPhone-17-Pro", "pad": "iPad-Pro-11-inch-M5-12GB"}
LAUNCH = """
final class KMPAppLaunchTests: XCTestCase {
    func testLaunch() {
        let options = XCTMeasureOptions()
        options.iterationCount = 3
        let app = XCUIApplication()
        app.launchArguments = ["--kmp-launch-preview"]
        measure(metrics: [XCTApplicationLaunchMetric(waitUntilResponsive: true)], options: options) {
            app.launch()
        }
        app.terminate()
    }
}
"""


def append(path, text):
    with path.open("a") as stream:
        stream.write("\n" + text + "\n")


def sandbox(bridged, name):
    """Build a copy of the actual app and test targets. Never install a probe on hardware."""
    dest = OUT / name
    for folder in ("BaseballMaster.xcodeproj", "BaseballMaster", "BaseballMasterTests",
                   "BaseballMasterUITests", "contracts/fixtures/ios-320-android-090"):
        shutil.copytree(ROOT / folder, dest / folder, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns("xcuserdata", "*.xcuserstate"))
    append(dest / "BaseballMasterUITests/BaseballMasterUITests.swift", LAUNCH)
    if bridged:
        tests = ROOT / "BaseballMasterTests"
        append(dest / "BaseballMaster/BaseballMasterApp.swift", (tests / "KMPAppleAdapter.swift").read_text())
        raw = (ROOT / "contracts/scoring-ab/pilot.json").read_bytes()
        fixture = 'private let kmpPilotFixtureBase64 = "' + base64.b64encode(raw).decode() + '"'
        append(dest / "BaseballMasterTests/PitchRulingTests.swift",
               fixture + "\n" + (tests / "KMPAppleTests.swift").read_text())
    return dest


def framework(simulator):
    with (KIT / "Info.plist").open("rb") as f:
        slices = plistlib.load(f)["AvailableLibraries"]
    (lib,) = [item for item in slices if item["SupportedPlatform"] == "ios"
              and item.get("SupportedPlatformVariant") == ("simulator" if simulator else None)
              and "arm64" in item["SupportedArchitectures"]]
    folder = KIT / lib["LibraryIdentifier"]
    binary = folder / lib["LibraryPath"] / "ScoringKit"
    if not binary.is_file():
        raise FileNotFoundError(binary)
    return binary


def build(stage, project, derived, arguments, bridged):
    params = ["/usr/bin/time", "-lp", "xcodebuild", "-project", str(project / "BaseballMaster.xcodeproj"),
              "-scheme", "BaseballMaster", "-derivedDataPath", str(derived),
              "-jobs", "3" if stage in ("base", "linked") else "2",
              "COMPILER_INDEX_STORE_ENABLE=NO"]
    if bridged:
        binary = framework(stage != "linked")
        params.append('FRAMEWORK_SEARCH_PATHS=$(inherited) "' + str(binary.parent.parent) + '"')
        fingerprints = {
            str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in (binary, ROOT / "contracts/scoring-ab/pilot.json",
                         ROOT / "BaseballMasterTests/KMPAppleAdapter.swift",
                         ROOT / "BaseballMasterTests/KMPAppleTests.swift")
        }
        (OUT / (stage + "-inputs.json")).write_text(json.dumps(fingerprints, indent=2) + "\n")
    path = OUT / (stage + ".log")
    print(stage, path, flush=True)
    with path.open("w") as stream:
        process = subprocess.run(params + arguments, cwd=project, stdout=stream, stderr=subprocess.STDOUT)
    contents = path.read_text(errors="replace")
    if process.returncode:
        errors = [line[:500] for line in contents.splitlines() if "error:" in line]
        raise RuntimeError("\n".join(errors[:10]) + "\n" + contents[-1500:])
    for line in contents.splitlines():
        if "KMP_APPLE " in line or "measured [" in line or "Executed " in line or line.startswith("real "):
            print(line)
    return contents


def release(stage):
    bridged = stage == "linked"
    dest = OUT / stage
    text = build(stage, sandbox(True, "release-host") if bridged else ROOT, dest,
                 ["-configuration", "Release", "-destination", "generic/platform=iOS",
                  "CODE_SIGNING_ALLOWED=NO", "build"], bridged)
    app = dest / "Build/Products/Release-iphoneos/BaseballMaster.app"
    executable = app / "BaseballMaster"
    data = executable.read_bytes()
    if (b"BMScoringPilot" in data) != bridged or (b"ScoringKitScoringProbe" in data) != bridged:
        raise RuntimeError(f"Unexpected bridge linkage in {executable}")
    summary = {"app_bytes": sum(p.stat().st_size for p in app.rglob("*") if p.is_file()),
               "executable_bytes": executable.stat().st_size,
               "seconds": float(re.search(r"^real\s+([0-9.]+)", text, re.MULTILINE).group(1))}
    print(summary)
    (OUT / (stage + ".json")).write_text(json.dumps(summary) + "\n")


def simulator(stage, runtime):
    mode = "pad" if stage == "pad" else "phone"
    bridged = stage != "baseline-launch"
    if bridged:
        framework(True)
    project = sandbox(bridged, "host" if bridged else "original")
    device = subprocess.check_output([
        "xcrun", "simctl", "create", "BM-scoring-" + uuid4().hex[:8],
        "com.apple.CoreSimulator.SimDeviceType." + MODELS[mode],
        "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")
    ], text=True).strip()
    try:
        args = ["-configuration", "Debug", "-destination", "platform=iOS Simulator,id=" + device,
                "-parallel-testing-enabled", "NO"]
        if bridged:
            args.append("-only-testing:BaseballMasterTests/KMPAppleTests")
        else:
            args.append("-only-testing:BaseballMasterTests/PitchRulingTests")
        if mode == "phone":
            args.append("-only-testing:BaseballMasterUITests/KMPAppLaunchTests")
        text = build(stage, project, OUT / "simulator", args + ["test"], bridged)
        if bridged and not all(marker in text for marker in ("KMP_APPLE stats ", "KMP_APPLE c02 ",
                "KMP_APPLE bench c02", "KMP_APPLE arc n=100", "testMalformedInput")):
            raise RuntimeError("Incomplete simulator probe")
        if mode == "phone" and "measured [" not in text:
            raise RuntimeError("Missing launch measurement")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", nargs="?", default="all", choices=STAGES + ("all",))
    parser.add_argument("--runtime", default="26.2")
    options = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    for stage in STAGES if options.stage == "all" else [options.stage]:
        if stage in ("base", "linked"):
            release(stage)
        else:
            simulator(stage, options.runtime)


if __name__ == "__main__":
    main()
