#!/usr/bin/env python3
"""Verify the production statistics tab on disposable simulators using the standard Debug scheme.

python3 scripts/validation/kmp-apple-statistics-live.py
python3 scripts/validation/kmp-apple-statistics-live.py --model iphone
python3 scripts/validation/kmp-apple-statistics-live.py --model ipad --reuse-build
python3 scripts/validation/kmp-apple-statistics-live.py --filter-only
python3 scripts/validation/kmp-apple-statistics-live.py --team-cups
python3 scripts/validation/kmp-apple-statistics-live.py --full --model iPhone-6.3
python3 scripts/validation/kmp-apple-statistics-live.py --team-cups --model iPhone-6.3 --dark --reuse-build
python3 scripts/validation/kmp-apple-statistics-live.py --many-cups --model iPhone-6.3

Only a successful run publishes original, unmodified XCTest attachments under screens/.
The separate runs/ folders preserve all earlier results and build logs.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/validation/3.3.0/statistics-live"
DERIVED = OUT / "DerivedDataUI"
MODELS = {"iphone": "iPhone-17-Pro-Max", "ipad": "iPad-Pro-11-inch-M5-12GB"}
REVIEW_MODELS = {"iPhone-6.3": "iPhone-17-Pro", "iPad-13": "iPad-Pro-13-inch-M4-8GB", "iPhone-6.9": "iPhone-17-Pro-Max"}
TEST = "-only-testing:BaseballMasterUITests/StatisticsScreens"
NO_CUPS = "-only-testing:BaseballMasterUITests/NoCupStatisticsScreens"
NO_CUP_SCENES = {"new-install", "history-without-cups", "two-games", "no-tournaments", "empty-tournament", "new-game-cup",
                 "scheduled-tournament", "scheduled-statistics"}
MANY = "-only-testing:BaseballMasterUITests/ManyCupStatisticsScreens"
LEGACY = "-only-testing:BaseballMasterUITests/BaseballMasterUITests/testV22TeamGameSelectionEmptyRestoreAndPlayerScope"
FILTER_SCENES = {"home-list", "home-all", "home-choice"}
CUP_SCENES = {"year-changed", "tournaments", "shared-tournaments", "unplayed", "create-personal", "personal-detail",
              "choose-participant", "direct-cups", "cup-menu", "merge-team", "merge-player"}
SCENES = {
    "overview", "tournament", "teams", "cup", "analysis", "pdf", "player", "filter", "date",
    "empty", "all-games", "create", "transfer", "reopened", "delete", "retained",
    "team-cups", "other-team-created", "team-switched", "no-team-cups",
} | FILTER_SCENES | CUP_SCENES


def run(command, log):
    print(log, flush=True)
    with log.open("w") as stream:
        process = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    text = log.read_text(errors="replace")
    if process.returncode:
        raise RuntimeError(text[-3000:])
    return text


def build(out, reuse):
    products = DERIVED / "Build/Products"
    if not reuse:
        run(["xcodebuild", "-project", ROOT / "BaseballMaster.xcodeproj", "-scheme", "BaseballMaster",
             "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
             "-derivedDataPath", DERIVED, "-parallel-testing-enabled", "NO", "-jobs", "2",
             "ARCHS=arm64", "COMPILER_INDEX_STORE_ENABLE=NO", TEST, LEGACY, MANY, NO_CUPS, "build-for-testing"], out / "build.log")
    manifest, = products.glob("BaseballMaster_iphonesimulator*-arm64.xctestrun")
    app = products / "Debug-iphonesimulator/BaseballMaster.app"
    binary = (app / "BaseballMaster.debug.dylib").read_bytes()
    for marker in (b"ScoringKitLiveScoring", b"ScoringKitSeasonEngine", b"ScoringKitPreparedSeason"):
        if marker not in binary:
            raise RuntimeError(f"Missing {marker} in the app binary")
    fixture, = products.glob("Debug-iphonesimulator/*.app/PlugIns/BaseballMasterUITests.xctest/season.json")
    if fixture.read_bytes() != (ROOT / "contracts/statistics-c/season.json").read_bytes():
        raise RuntimeError("The UI test target was built with a different fixture")
    return manifest, {
        "appSha256": hashlib.sha256(binary).hexdigest(),
        "fixtureSha256": hashlib.sha256(fixture.read_bytes()).hexdigest(),
    }


def report_dir(dark):
    return OUT / "dark" if dark else OUT


def export(bundle, expected, root):
    dest = bundle.with_suffix(".attachments")
    subprocess.run(["xcrun", "xcresulttool", "export", "attachments", "--path", bundle, "--output-path", dest],
                   stdout=subprocess.DEVNULL, check=True)
    found = {}
    for case in json.loads((dest / "manifest.json").read_text()):
        for item in case["attachments"]:
            match = re.search(r"stats-live-([a-z-]+)", item["suggestedHumanReadableName"])
            if not match:
                continue
            key = match[1]
            png = dest / item["exportedFileName"]
            blob = png.read_bytes()
            if key in found or not blob.startswith(b"\x89PNG\r\n\x1a\n"):
                raise RuntimeError(f"Duplicate or invalid screenshot {key} in {bundle}")
            found[key] = {
                "attachment": str(png.relative_to(root)),
                "pixels": struct.unpack(">II", blob[16:24]),
                "sha256": hashlib.sha256(blob).hexdigest(),
            }
    if set(found) != expected:
        raise RuntimeError(f"Missing/unexpected screenshots {set(found) ^ expected} in {bundle}")
    return found


def simulate(model, manifest, digest, out, runtime, filter_only, many_cups=False, *, dark=False, full=False, no_cups=False):
    cups_only = model in REVIEW_MODELS and not full
    product = (REVIEW_MODELS if model in REVIEW_MODELS else MODELS)[model]
    prefix = "BM-NoCup" if no_cups else "BM-LiveStats"
    name = f"{prefix}-{model}-{uuid4().hex[:10]}"
    device = subprocess.check_output(["xcrun", "simctl", "create", name,
                                      "com.apple.CoreSimulator.SimDeviceType." + product,
                                      "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")],
                                     text=True).strip()
    bundle = out / f"{model}.xcresult"
    try:
        run(["xcrun", "simctl", "bootstatus", device, "-b"], out / f"{model}-boot.log")
        if dark:
            run([sys.executable, Path(__file__).with_name("simulator_dark.py"), device],
                out / f"{model}-appearance.log")
        subprocess.run(["xcrun", "simctl", "status_bar", device, "override", "--time", "9:41",
                        "--batteryState", "charged", "--batteryLevel", "100"], check=True)
        selection = [TEST + "/testTeamCupChoice"] if cups_only else [
            TEST + "/testAllGamesSelectionAndAccessibility" if filter_only else TEST, LEGACY]
        if no_cups:
            selection = [NO_CUPS]
        elif many_cups:
            selection = [MANY]
        run(["xcodebuild", "test-without-building", "-xctestrun", manifest,
             "-destination", "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
             "-resultBundlePath", bundle, *selection], out / f"{model}.log")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)
    result = json.loads(subprocess.check_output(
        ["xcrun", "xcresulttool", "get", "test-results", "summary", "--path", bundle]))
    expected_tests = 1 if cups_only else 2 if filter_only else 4
    if result["result"] != "Passed" or result["passedTests"] != expected_tests or result["totalTestCount"] != expected_tests:
        raise RuntimeError("Incomplete UI test: " + str(bundle))
    expected = NO_CUP_SCENES if no_cups else CUP_SCENES if cups_only else FILTER_SCENES if filter_only else SCENES
    root = report_dir(dark)
    shots = export(bundle, {"many-closed", "many-open", "many-chosen"} if many_cups else expected, root)
    summary = {**digest, "model": product, "runtime": runtime, "result": result,
               "xcresult": str(bundle.relative_to(OUT)), "screens": shots}
    screens = root / "screens"
    screens.mkdir(exist_ok=True)
    for key, item in shots.items():
        shutil.copyfile(root / item["attachment"], screens / f"{model}-{key}.png")
    report = model + ("-filter" if filter_only else "-many" if many_cups else "-no-cups" if no_cups else "") + ".json"
    for directory in (out, root):
        (directory / report).write_text(json.dumps(summary, indent=2) + "\n")
    print(f"{model} passed, {len(shots)} original screenshots in {screens}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", choices=[*MODELS, *REVIEW_MODELS])
    parser.add_argument("--runtime", default="26.2")
    parser.add_argument("--dark", action="store_true", help="Check dark mode and save results separately under dark/")
    cases = parser.add_mutually_exclusive_group()
    cases.add_argument("--filter-only", action="store_true", help="Only check the match list and existing team/player filter")
    cases.add_argument("--full", action="store_true", help="Run the full flow at a review size including a 6.3-inch iPhone")
    cases.add_argument("--team-cups", action="store_true", help="Verify team selection at the three review sizes")
    cases.add_argument("--no-cups", action="store_true", help="Check fresh installs, old history and assigning the first personal cup")
    cases.add_argument("--many-cups", action="store_true", help="Verify the compact menu with 24 tournaments")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--build-only", action="store_true")
    mode.add_argument("--reuse-build", action="store_true", help="Reuse this script's last UI build")
    args = parser.parse_args()
    models = REVIEW_MODELS if args.team_cups or args.many_cups or args.no_cups or args.full else MODELS
    if args.model and args.model not in models:
        parser.error("Use --team-cups, --full, --no-cups or --many-cups with the review sizes only")
    out = report_dir(args.dark) / "runs" / uuid4().hex[:10]
    out.mkdir(parents=True)
    manifest, digest = build(out, args.reuse_build)
    if not args.build_only:
        for model in ([args.model] if args.model else models):
            simulate(model, manifest, digest, out, args.runtime, args.filter_only, args.many_cups, dark=args.dark, full=args.full, no_cups=args.no_cups)


if __name__ == "__main__":
    main()
