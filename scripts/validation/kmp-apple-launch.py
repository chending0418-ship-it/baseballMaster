#!/usr/bin/env python3
"""ABBA iPhone launch comparison, separated from the A+B functional evidence.

Run after kmp-apple.py phone. The signed B app comes from the successful phone
test. The two arms use exactly the same UI runner and portable XCTest manifest.
"""
import argparse
import hashlib
import json
from pathlib import Path
import plistlib
import re
import runpy
import shutil
import statistics
import subprocess
import time
from uuid import uuid4

APPLE = runpy.run_path(str(Path(__file__).with_name("kmp-apple.py")))
ROOT = APPLE["ROOT"]
CACHE = APPLE["OUT"]
OUT = CACHE.parent / "apple-pair"
TEST = "-only-testing:BaseballMasterUITests/KMPAppLaunchTests"
APP = Path("Debug-iphonesimulator/BaseballMaster.app")
DYLIB = "BaseballMaster.debug.dylib"


def read(*args):
    return subprocess.check_output(args, text=True).strip()


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def products(arm):
    return OUT / (arm + "-DD") / "Build/Products"


def manifest(arm):
    (file,) = products(arm).glob("*.xctestrun")
    return file


def execute(name, *args):
    log = OUT / (str(name) + ".log")
    print(name, log, flush=True)
    with log.open("w") as output:
        subprocess.run(args, check=True, cwd=OUT, stdout=output, stderr=subprocess.STDOUT)
    return log.read_text(errors="replace")


def baseline():
    project = APPLE["sandbox"](False, OUT / "A")
    execute("build-A", "xcodebuild", "-project", project / "BaseballMaster.xcodeproj", "-scheme",
            "BaseballMaster", "-configuration", "Debug", "-derivedDataPath", OUT / "A-DD",
            "-destination", "generic/platform=iOS Simulator", "ARCHS=arm64", "-jobs", "2",
            "COMPILER_INDEX_STORE_ENABLE=NO", TEST, "build-for-testing")


def prepare_pair():
    # Use just one XCTest runner. Both app bundles are local, simulator-signed
    # build products. Never change their contents or install on a personal device.
    if "** TEST SUCCEEDED **" not in (CACHE / "phone.log").read_text():
        raise RuntimeError("Run kmp-apple.py phone first")
    for name, sha in json.loads((CACHE / "phone-inputs.json").read_text()).items():
        if digest(ROOT / name) != sha:
            raise RuntimeError("Stale simulator inputs: " + name)
    ui = "BaseballMasterUITests/BaseballMasterUITests.swift"
    if digest(OUT / "A" / ui) != digest(CACHE / "host" / ui):
        raise RuntimeError("UI launch tests differ")
    source = CACHE / "simulator/Build/Products" / APP
    if b"__TESTROOT__" not in manifest("A").read_bytes():
        raise RuntimeError("Expected relocatable test products")
    # B-DD contains only copies created below. Refresh the runner and app together
    # on each prepare, leaving previous run logs and result bundles untouched.
    if products("B").exists():
        shutil.rmtree(products("B"))
    shutil.copytree(products("A"), products("B"), symlinks=True,
                    ignore=shutil.ignore_patterns("BaseballMaster.app"))
    shutil.copytree(source, products("B") / APP, symlinks=True)
    if digest(products("B") / APP / DYLIB) != digest(source / DYLIB):
        raise RuntimeError("Linked binary changed in transit")
    inspect()


def inspect():
    result = {}
    for arm in "AB":
        bundle = products(arm) / APP
        runner = bundle.parent / "BaseballMasterUITests-Runner.app/PlugIns/BaseballMasterUITests.xctest/BaseballMasterUITests"
        subprocess.run(["codesign", "--verify", "--deep", "--strict", bundle], check=True)
        linked = "_OBJC_CLASS_$_ScoringKitScoringProbe" in read("xcrun", "nm", "-g", bundle / DYLIB)
        if linked != (arm == "B"):
            raise RuntimeError(f"Invalid linkage in {arm}")
        info = plistlib.loads((bundle / "Info.plist").read_bytes())
        result[arm] = dict(binary=digest(bundle / DYLIB), manifest=digest(manifest(arm)), runner=digest(runner), linked=linked,
                           identifier=info["CFBundleIdentifier"], version=info["CFBundleVersion"])
    for key in ("identifier", "version", "manifest", "runner"):
        if result["A"][key] != result["B"][key]:
            raise RuntimeError("Inconsistent " + key)
    (OUT / "arms.json").write_text(json.dumps(result, indent=2) + "\n")
    return result


def idle():
    samples = []
    for _ in range(25):
        report = read("top", "-l", "2", "-s", "1", "-n", "0")
        samples.append(float(re.findall(r"([\d.]+)% idle", report)[-1]))
        if len(samples) >= 2 and min(samples[-2:]) >= 40:
            break
    print("CPU idle %", samples, flush=True)
    return samples


def measure(runtime):
    artifacts = inspect()
    run = OUT / ("run-" + time.strftime("%Y%m%d-%H%M%S"))
    run.mkdir()
    summary = {"runtime": runtime, "arms": artifacts, "before_boot_idle": idle(), "rounds": []}
    device = read("xcrun", "simctl", "create", "BM-KMP-pair-" + uuid4().hex[:8],
                  "com.apple.CoreSimulator.SimDeviceType." + APPLE["MODELS"]["phone"],
                  "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-"))
    summary["device"] = device
    try:
        execute(run / "boot", "xcrun", "simctl", "bootstatus", device, "-b")
        time.sleep(15)
        for index, arm in enumerate("ABBA", 1):
            name = run / (str(index) + "-" + arm)
            subprocess.run(["xcrun", "simctl", "install", device, products(arm) / APP], check=True)
            def installed_digest():
                path = read("xcrun", "simctl", "get_app_container", device, artifacts[arm]["identifier"], "app")
                sha = digest(Path(path) / DYLIB)
                if sha != artifacts[arm]["binary"]:
                    raise RuntimeError("Simulator installed the wrong binary")
                return sha
            sample = {"arm": arm, "before": installed_digest(), "idle": idle()}
            log = execute(name, "xcodebuild", "test-without-building", "-xctestrun", manifest(arm),
                          "-destination", "platform=iOS Simulator,id=" + device, "-resultBundlePath",
                          str(name) + ".xcresult", "-parallel-testing-enabled", "NO", TEST)
            sample["after"] = installed_digest()
            values = re.findall(r"ApplicationFirstFramePresentationResponsive.*?values: (\[.*?\])", log)
            if len(values) != 1 or not re.search(r"\*\* TEST(?: EXECUTE)? SUCCEEDED \*\*", log):
                raise RuntimeError("Incomplete launch test: " + str(name))
            sample["seconds"] = json.loads(values[0])
            if len(sample["seconds"]) != 3:
                raise RuntimeError("Expected three measured launches")
            print(arm, sample["seconds"], flush=True)
            summary["rounds"].append(sample)
            (run / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)
    for arm in "AB":
        values = [s for row in summary["rounds"] if row["arm"] == arm for s in row["seconds"]]
        summary[arm] = {"median": statistics.median(values), "mean": statistics.mean(values), "n": len(values)}
        print(arm, summary[arm])
    (run / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", nargs="?", choices=("all", "prepare", "measure"), default="all")
    parser.add_argument("--runtime", default="26.2")
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    if args.stage != "measure":
        baseline()
        prepare_pair()
    if args.stage != "prepare":
        measure(args.runtime)
