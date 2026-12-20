#!/usr/bin/env python3
"""Exercise the original iOS scoring desk with a new, disposable on-disk match.

python3 scripts/validation/kmp-apple-live.py --baseline d05ccb4
python3 scripts/validation/kmp-apple-live.py
python3 scripts/validation/kmp-apple-live.py --model phone --dark
swift scripts/validation/kmp-apple-live-diff.swift <before/screens> <after/screens>

Each run prints its output location. If a previous result exists, a new
directory is created alongside it so that earlier evidence stays available.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/validation/3.3.0/kmp-live"
TEST = "-only-testing:BaseballMasterUITests/PitchRulingUITests/testLiveDeskWalkUndoRecoveryAndStrikeout"
MODELS = {"phone": "iPhone-17-Pro-Max", "pad": "iPad-Pro-11-inch-M5-12GB"}
SHOTS = {"opening", "full-count", "first-walk", "loaded", "walk", "undo", "redo", "decision", "wild", "reopened", "strikeout"}


def run(command, log):
    print(log, flush=True)
    with log.open("w") as stream:
        process = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    text = log.read_text(errors="replace")
    if process.returncode:
        raise RuntimeError(text[-2200:])
    return text


def baseline_source(commit, dest):
    # Pin the app and Xcode project. Overlay only our UI test from this checkout.
    ref = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options", commit + "^{commit}"],
                                  cwd=ROOT, text=True).strip()
    dest.mkdir()
    with subprocess.Popen(["git", "archive", ref, "BaseballMaster", "BaseballMaster.xcodeproj",
                           "BaseballMasterTests", "BaseballMasterUITests", "contracts/fixtures"],
                          cwd=ROOT, stdout=subprocess.PIPE) as archive:
        subprocess.run(["tar", "-x", "-C", dest], stdin=archive.stdout, check=True)
        if archive.wait():
            raise RuntimeError("Could not export baseline " + ref)
    case = "BaseballMasterUITests/PitchRulingUITests.swift"
    shutil.copyfile(ROOT / case, dest / case)
    (dest.parent / "baseline.txt").write_text(ref + "\n")


def check_binary(out, baseline):
    app = out / "DerivedData/Build/Products/Debug-iphonesimulator/BaseballMaster.app"
    inputs = [app / "BaseballMaster", app / "BaseballMaster.debug.dylib"]
    report = {}
    for item in inputs:
        if item.is_file():
            binary = item.read_bytes()
            report[item.name] = {"sha256": hashlib.sha256(binary).hexdigest(),
                                 "liveEngine": b"ScoringKitLiveScoring" in binary}
    if not report or any(item["liveEngine"] for item in report.values()) == baseline:
        raise RuntimeError(f"Unexpected engine linkage in {app}")
    (out / "binary.json").write_text(json.dumps(report, indent=2) + "\n")


def build(source, out):
    derived = out / "DerivedData"
    run(["xcodebuild", "-project", source / "BaseballMaster.xcodeproj", "-scheme", "BaseballMaster",
         "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
         "-derivedDataPath", derived, "-parallel-testing-enabled", "NO", "-jobs", "2", "ARCHS=arm64",
         "COMPILER_INDEX_STORE_ENABLE=NO", TEST, "build-for-testing"], out / "build.log")
    check_binary(out, source != ROOT)
    test_run, = (derived / "Build/Products").glob("BaseballMaster_iphonesimulator*-arm64.xctestrun")
    return test_run


def export(bundle, model):
    dest = bundle.with_suffix(".attachments")
    subprocess.run(["xcrun", "xcresulttool", "export", "attachments", "--path", bundle, "--output-path", dest],
                   stdout=subprocess.DEVNULL, check=True)
    screens = bundle.parent / "screens"
    screens.mkdir(exist_ok=True)
    found = set()
    for case in json.loads((dest / "manifest.json").read_text()):
        for item in case["attachments"]:
            match = re.search(r"live-desk-([a-z-]+)", item["suggestedHumanReadableName"])
            if not match:
                continue
            key = match[1]
            png = dest / item["exportedFileName"]
            if key in found or not png.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"):
                raise RuntimeError(f"Duplicate or invalid attachment {key}")
            found.add(key)
            shutil.copyfile(png, screens / f"{model}-{key}.png")
    if found != SHOTS:
        raise RuntimeError(f"Unexpected set of screenshots {found} in {bundle}")


def verify_trace(device, path, baseline):
    run(["xcrun", "simctl", "spawn", device, "log", "show", "--style", "compact", "--last", "30m",
         "--predicate", 'process == "BaseballMaster" AND eventMessage CONTAINS "BM_KMP_LIVE"'], path)
    check_trace(path, baseline)


def check_trace(path, baseline):
    log = path.read_text()
    rows = re.findall(r"BM_KMP_LIVE pitch=(\S+) balls=(\d+) strikes=(\d+) result=(\S+)", log)
    actual = [(pitch, int(balls), int(strikes), result) for pitch, balls, strikes, result in rows]
    # The user undoes pitch 12 and records it again as a wild pitch.
    # Two BB calls here produce one retained pitch, as checked in XCUITest.
    expected = [] if baseline else [
        ("B", 1, 0, "B"), ("C", 1, 1, "C"), ("S", 1, 2, "S"), ("F", 1, 2, "F"),
        ("B", 2, 2, "B"), ("B", 3, 2, "B"), ("B", 4, 2, "BB"),
        ("C", 0, 1, "C"), ("B", 1, 1, "B"), ("B", 2, 1, "B"), ("B", 3, 1, "B"),
        ("B", 4, 1, "BB"), ("B", 4, 1, "BB"),
        ("C", 0, 1, "C"), ("C", 0, 2, "C"), ("C", 0, 3, "ꓘ"),
    ]
    if actual != expected or log.count("BM_KMP_LIVE") != len(expected):
        raise RuntimeError(f"Unexpected scoring route {actual}, see {path}")


def simulate(model, test_run, out, runtime, baseline, *, dark=False):
    name = f"BM-LiveDesk-{model}-{uuid4().hex[:10]}"
    device = subprocess.check_output(["xcrun", "simctl", "create", name,
                                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[model],
                                      "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")],
                                     text=True).strip()
    try:
        run(["xcrun", "simctl", "bootstatus", device, "-b"], out / f"{model}-boot.log")
        if dark:
            run([sys.executable, Path(__file__).with_name("simulator_dark.py"), device],
                out / f"{model}-appearance.log")
        subprocess.run(["xcrun", "simctl", "status_bar", device, "override", "--time", "9:41",
                        "--batteryState", "charged", "--batteryLevel", "100"], check=True)
        bundle = out / f"{model}.xcresult"
        text = run(["xcodebuild", "test-without-building", "-xctestrun", test_run,
                    "-destination", "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
                    "-resultBundlePath", bundle, TEST], out / f"{model}.log")
        if "** TEST EXECUTE SUCCEEDED **" not in text or " skipped (" in text:
            raise RuntimeError("Incomplete UI test: " + str(bundle))
        export(bundle, model)
        verify_trace(device, out / f"{model}-engine.log", baseline)
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--baseline", help="Export a previous Git revision and assert no live scoring trace")
    parser.add_argument("--model", choices=MODELS, help="Verify just one screen size")
    parser.add_argument("--runtime", default="26.2")
    parser.add_argument("--dark", action="store_true", help="Check dark mode and save results separately under dark/")
    args = parser.parse_args()
    dest = (OUT / "dark" if args.dark else OUT) / ("before" if args.baseline else "after")
    if dest.exists():
        dest = dest.with_name(dest.name + "-" + uuid4().hex[:8])
    dest.mkdir(parents=True)
    source = ROOT
    if args.baseline:
        source = dest / "repo"
        baseline_source(args.baseline, source)
    test_run = build(source, dest)
    for model in ([args.model] if args.model else MODELS):
        simulate(model, test_run, dest, args.runtime, bool(args.baseline), dark=args.dark)
    print("Verified", dest / "screens")


if __name__ == "__main__":
    main()
