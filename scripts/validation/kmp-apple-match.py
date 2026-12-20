#!/usr/bin/env python3
"""Verify the private local KMP route across two XCTest processes, plus a separate Swift GameStore replay."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import runpy
import shutil
import subprocess
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-season-play/apple"
HOST = OUT / "host"
DERIVED = OUT / "DerivedData"
PRODUCTS = DERIVED / "Build/Products"
KIT = OUT.parent / "XCFrameworks/release/ScoringKit.xcframework/ios-arm64-simulator"
MODELS = runpy.run_path(str(Path(__file__).with_name("kmp-apple-pitches.py")))["MODELS"]
FIXTURE = ROOT / "contracts/season-play/series.json"
STORE = ROOT / "BaseballMaster/MatchLab/OfflineTrialStore.swift"
TESTS = [ROOT / f"BaseballMasterTests/MatchLab{label}Tests.swift" for label in ("Offline", "Comparison")]
BASE = "-only-testing:BaseballMasterTests/MatchLab"
OPENING = BASE + "OfflineTests/testOpeningBeforeProcessRestart"
RESUME = BASE + "OfflineTests/testReopenInAnotherProcessAndFinish"
FAULTS = BASE + "OfflineTests/testRefusedAndFailedWritesPreserveCommittedBytes"
ROUTES = BASE + "OfflineTests/testOfflineRoutesAndPreservedOriginalAfterFinal"
SWIFT = BASE + "ComparisonTests/testSameSeasonPlayOnNativeGameStore"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprints():
    files = [FIXTURE, KIT / "ScoringKit.framework/ScoringKit", STORE, *TESTS, Path(__file__).resolve()]
    files += list((ROOT / "BaseballMaster").glob("*.swift"))
    return {str(file.relative_to(ROOT)): sha(file) for file in sorted(files)}


def run(stage, args):
    log = OUT / (stage + ".log")
    print(stage, log, flush=True)
    with log.open("w") as stream:
        result = subprocess.run(["xcodebuild", "-jobs", "1", *args], cwd=HOST, stdout=stream, stderr=subprocess.STDOUT)
    text = log.read_text(errors="replace")
    for line in text.splitlines():
        if any(key in line for key in ("error:", "BM_OFFLINE ", "BM_SWIFT_ORACLE", "BM_GUARDS", "Executed ", "** TEST")):
            print(line[:400], flush=True)
    if result.returncode:
        raise RuntimeError(text[-1500:])
    return text


def build():
    identities = fingerprints()
    for folder in ("BaseballMaster.xcodeproj", "BaseballMaster", "BaseballMasterTests", "BaseballMasterUITests",
                   "contracts/fixtures/ios-320-android-090"):
        shutil.copytree(ROOT / folder, HOST / folder, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns("xcuserdata", "*.xcuserstate"))
    (HOST / "BaseballMaster/BaseballMasterApp.swift").write_text(
        "import SwiftUI\n@main struct BaseballMasterApp: App {\n"
        "    var body: some Scene { WindowGroup { Color.clear } }\n}\n" + STORE.read_text())
    with (HOST / "BaseballMasterTests/PitchRulingTests.swift").open("a") as stream:
        encoded = base64.b64encode(FIXTURE.read_bytes()).decode()
        stream.write('\nprivate let offlineLabCases = Data(base64Encoded: "' + encoded + '")!\n')
        for path in TESTS:
            stream.write("\n" + path.read_text())
    run("build", ["-project", str(HOST / "BaseballMaster.xcodeproj"), "-scheme", "BaseballMaster",
                  "-configuration", "Debug", "-derivedDataPath", str(DERIVED),
                  "-destination", "generic/platform=iOS Simulator", "ARCHS=arm64",
                  "COMPILER_INDEX_STORE_ENABLE=NO", 'FRAMEWORK_SEARCH_PATHS=$(inherited) "' + str(KIT) + '"',
                  OPENING, RESUME, FAULTS, ROUTES, SWIFT, "build-for-testing"])
    (OUT / "inputs.json").write_text(json.dumps(identities, indent=2) + "\n")


def retained(device):
    root = subprocess.check_output(["xcrun", "simctl", "get_app_container", device,
                                    "com.jasonchen.baseballmaster", "data"], text=True).strip()
    return Path(root) / "Documents/OfflineLab"


def simulate(stage, runtime):
    if json.loads((OUT / "inputs.json").read_text()) != fingerprints():
        raise RuntimeError("Rebuild required")
    (xctestrun,) = PRODUCTS.glob("BaseballMaster_iphonesimulator*.xctestrun")
    unique = uuid4().hex[:10]
    device = subprocess.check_output(["xcrun", "simctl", "create", "BM-offline-" + unique,
                                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[stage],
                                      "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")], text=True).strip()

    def launch(phase, names):
        bundle = OUT / f"{stage}-{phase}-{unique}.xcresult"
        return run(f"{stage}-{phase}", ["test-without-building", "-xctestrun", str(xctestrun), "-destination",
                   "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
                   "-resultBundlePath", str(bundle), *names])

    try:
        subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True, stdout=subprocess.DEVNULL)
        first = launch("opening", [OPENING])
        checkpoint = OUT / f"{stage}-120.record"
        shutil.copyfile(retained(device) / "record.json", checkpoint)
        second = launch("continuation", [RESUME, FAULTS])
        folder = retained(device)
        receipt = json.loads((folder / "receipt.json").read_text())
        if receipt["sha256"] != sha(checkpoint):
            raise RuntimeError("Unexpected checkpoint")
        final = OUT / f"{stage}-final.record"
        shutil.copyfile(folder / "record.json", final)
        trace = json.loads((folder / "opening.json").read_text()) + json.loads((folder / "continuation.json").read_text())
        if len(trace) != 305:
            raise RuntimeError("Incomplete event trace")
        (OUT / f"{stage}-trace.json").write_text(json.dumps(trace, ensure_ascii=False, separators=(",", ":")) + "\n")
        text = first + "\n" + second
        (OUT / f"{stage}.log").write_text(text)
        pids = re.findall(r"BM_OFFLINE \w+ pid=(\d+)", text)
        if len(pids) != 2 or len(set(pids)) != 2 or int(pids[0]) != receipt["pid"]:
            raise RuntimeError("Expected two different Apple test processes")
        cases = json.loads(FIXTURE.read_text())
        values = [(name, json.loads(data)) for name, data in re.findall(r"BM_GAME (\S+) (\{[^\n]*\})", text)]
        if values != [(item["name"], item["expected"]) for item in cases] or "BM_GUARDS " not in text:
            raise RuntimeError("Missing or incorrect KMP results")
        oracle = launch("native", [SWIFT, ROUTES])
        if "BM_ROUTE " not in oracle or "BM_SWIFT_INDEX " not in oracle:
            raise RuntimeError("Missing route or history index verification")
        if sha(retained(device) / "record.json") != sha(final):
            raise RuntimeError("Swift comparison unexpectedly changed the trial document")
        native = [(name, json.loads(data)) for name, data in re.findall(r"BM_SWIFT_GAME (\S+) (\{[^\n]*\})", oracle)]
        if len(native) != len(values):
            raise RuntimeError("Missing Swift results")
        for (name, row), (label, expected) in zip(native, values):
            if name != label or len(row) != 14 or any(expected[k] != v for k, v in row.items()):
                raise RuntimeError(f"Swift comparison mismatch at {name}")
        (OUT / f"{stage}.log").write_text(text + "\n" + oracle)
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)
        print("Deleted dedicated simulator", device, flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("stage", nargs="?", choices=["all", "build", "phone", "pad"], default="all")
    cli.add_argument("--runtime", default="26.2")
    cli.add_argument("--reuse-build", action="store_true")
    args = cli.parse_args()
    if not args.reuse_build:
        build()
    for key in MODELS:
        if args.stage in (key, "all"):
            simulate(key, args.runtime)
