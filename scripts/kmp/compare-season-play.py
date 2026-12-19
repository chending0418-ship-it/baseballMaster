#!/usr/bin/env python3
"""Compare the independent 300-pitch oracle, saved matches and host receipts. No app data access."""
import argparse
import json
from pathlib import Path
import re
import runpy
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-season-play"
SCRIPT = Path(__file__).resolve()
D = runpy.run_path(str(SCRIPT.with_name("compare-pitches.py")))
require, hashes, digest, suite_count = (D[n] for n in ("require", "hashes", "digest", "suite_count"))
ORACLE = runpy.run_path(str(SCRIPT.with_name("make-series.py")))
FIXTURE = ORACLE["FIXTURE"]
JAR = OUT / "libs/scoring-engine-jvm.jar"
FRAMEWORK = OUT / "XCFrameworks/release/ScoringKit.xcframework/ios-arm64-simulator/ScoringKit.framework/ScoringKit"


def compare(label, expected, actual):
    # JSON bool must not compare equal to number 1. Stop at the first invalid operation.
    require(type(expected) is type(actual), f"{label} unexpected type")
    if isinstance(expected, list):
        require(len(expected) == len(actual), f"{label} unexpected length {len(actual)}")
        for i, (left, right) in enumerate(zip(expected, actual), 1):
            compare(f"{label}[{i}]", left, right)
    elif isinstance(expected, dict):
        require(expected.keys() == actual.keys(), f"{label} different fields {expected.keys() ^ actual.keys()}")
        for key in expected:
            compare(f"{label}.{key}", expected[key], actual[key])
    else:
        require(actual == expected, f"{label} expected {expected!r}, got {actual!r}")


def shared():
    files = hashes(OUT / "season-play.sha256", ROOT)
    for source in [JAR, FIXTURE, FRAMEWORK, *(ROOT / "shared/scoring-engine/src").rglob("*.kt")]:
        require(str(source) in files, f"Missing input {source}")
    suites = suite_count(OUT / "test-results/jvmTest")
    log = (OUT / "native-tests.log").read_text()
    n = sum(suites.values())
    require(n >= 158 and re.search(rf"\[\s*PASSED\s*\] {n} tests\.", log), "Missing KMP tests")
    for suite, count in suites.items():
        name = re.escape(suite.split("[")[0].split(".")[-1])
        require(re.search(rf"\b{count} tests? from cc\.baseballmaster\.scoring\.(?:rules\.)?{name}\b", log),
                f"Missing Kotlin/Native suite {suite}")
    subprocess.run([sys.executable, str(ROOT / "scripts/validation/verify-pitch-parity.py"),
                    "--jvm", str(OUT / "test-results/jvmTest"), "--native", str(OUT / "native-tests.log"),
                    "--output", str(OUT / "parity.json")], check=True)
    return dict(suites=suites, testsPerRuntime=n, manifest=digest(OUT / "season-play.sha256"),
                jar=digest(JAR), simulator=digest(FRAMEWORK), inputs=len(files))


def reference(trace):
    files = [OUT / f"reference-{mode}.json" for mode in ("parity", "protection")]
    results, protected = [json.loads(path.read_text()) for path in files]
    for data in (results, protected):
        require(data["sha256"]["kmp.jar"] == digest(JAR) and data["sha256"]["series.json"] == digest(FIXTURE),
                "Old JVM reference results")
    compare("Old Android binary", results["sha256"]["android.jar"], protected["sha256"]["android.jar"])
    require(results["differences"] == [] and results["steps"][0]["step"] == 0, "Old Android discrepancy")
    actual = [dict(id=row["id"], action=row["action"], **row["frame"]) for row in results["steps"][1:]]
    compare("Old Android", trace, actual)
    require(protected["writeDenied"] is True and protected["originalPitches"] == 4, "Write check failed")
    compare("Recovery", dict(ID_CONFLICT=True, ACCESS_DENIED=True, DAMAGED_RECORD=True),
            protected["statePreservedAfter"])
    return dict(states=len(actual) + 1, differences=0, files={path.name: digest(path) for path in files})


def record(path, expected):
    checksum, body = path.read_bytes().split(b".", 1)
    value = 2166136261
    for byte in body:
        value = ((value ^ byte) * 16777619) & 0xffffffff
    require(f"{value:08x}".encode() == checksum, f"Bad record checksum: {path}")
    compare(path.name, expected, json.loads(body))
    return digest(path)


def frames(label, log):
    return [(name, json.loads(body)) for name, body in re.findall(label + r" (\w+) (\{[^\n]*\})", log)]


def host(device, folder, rows, trace):
    android = device == "android"
    logfile = folder / ("device.log" if android else f"{device}.log")
    tracefile = folder / ("trace.json" if android else f"{device}-trace.json")
    log = logfile.read_text(errors="replace")
    compare(device, trace, json.loads(tracefile.read_text()))
    stages = frames("BM_GAME", log)
    names = [row["name"] for row in rows]
    compare(device + ".stages", names, [name for name, _ in stages])
    compare(device + ".frames", [row["expected"] for row in rows], [frame for _, frame in stages])
    require("BM_ROUTE " in log, device + " route checks missing")
    result = dict(log=digest(logfile), trace=digest(tracefile), operations=len(trace),
                  checkpoints=len(stages), records={}, final=stages[-1][1])
    if android:
        inputs = hashes(folder / "inputs.txt", folder.parents[2])
        hashes(folder / "evidence.txt", folder.parents[2])
        require({digest(JAR), digest(FIXTURE)} <= set(inputs.values()), "Android used different inputs")
        for key in ("start", "resume"):
            require("OK (1 test)" in (folder / f"instrument-{key}.log").read_text(), f"Android {key}")
        require("BM_TRANSACTION " in log and "BM_RESPONSIBILITY halves=18 pitches=300 runs=1 B9=1 B10=0" in log,
                "Android fault or responsibility tests missing")
        require("BM_SINGLE commits=305 restored=1 retries=1 trace=equal record=equal " in log,
                "Android individual recording missing")
        compare("Android single writes", trace, json.loads((folder / "trace-single.json").read_text()))
        require(digest(folder / "single.record") == digest(folder / "resume.record"), "Single-write final record")
        result["singleWrites"] = 305
        owners = re.findall(r"BM_OWNER leg=(\w+) pid=(\d+) writes=(\d+) count=(\d+) digest=([0-9a-f]{64}) "
                            r"internet=denied bytesBefore=0 bytesAfter=0 official=absent", log)
        legs = ["start", "resume"]
        files = [folder / f"{key}.record" for key in legs]
        result["batchMs"] = {key: int(ms) for key, ms in re.findall(r"BM_HOST (\w+) elapsedMs=(\d+)", log)}
        require(list(result["batchMs"]) == names, "Missing Android measurements")
    else:
        inputs = json.loads((folder / "inputs.json").read_text())
        for path, sha in inputs.items():
            require(digest(ROOT / path) == sha, "Changed Apple input " + path)
        require({digest(FIXTURE), digest(FRAMEWORK)} <= set(inputs.values()), "Apple used different inputs")
        require("BM_GUARDS " in log and "BM_SWIFT_INDEX " in log and "BM_SWIFT_ORACLE " in log and
                "TEST EXECUTE FAILED" not in log and log.count("** TEST EXECUTE SUCCEEDED **") >= 3,
                f"Incomplete {device} result")
        owners = re.findall(r"BM_OFFLINE (\w+) pid=(\d+) writes=(\d+) steps=(\d+) ms=\d+ sha256=([0-9a-f]{64})", log)
        legs = ["opening", "continuation"]
        files = [folder / f"{device}-{key}.record" for key in ("120", "final")]
        swift = frames("BM_SWIFT_GAME", log)
        compare(device + ".Swift", names, [key for key, _ in swift])
        for (key, frame), (_, other) in zip(stages, swift):
            expected = {k: v for k, v in frame.items() if k not in {"corrected", "revision"}}
            compare(device + ".Swift." + key, expected, other)
        result["swiftFields"] = len(expected)
        result["legMs"] = {key: int(ms) for key, ms in re.findall(r"BM_OFFLINE (\w+) pid=.*? ms=(\d+)", log)}
    require(len(owners) == 2 and owners[0][1] != owners[1][1], device + " missing restart")
    steps = [step for row in rows for step in row["request"]["steps"]]
    for (key, pid, writes, count, sha), leg, file, end, changes, actions in zip(
            owners, legs, files, (122, 305), (7, 5), (122, 183)):
        require(key == leg and int(writes) == changes and int(count) == actions, device + " wrong writes " + key)
        saved = dict(format=1, header=rows[0]["request"]["opening"], steps=steps[:end])
        require(record(file, saved) == sha, device + " receipt mismatch " + leg)
        result["records"][leg] = dict(sha256=sha, pid=int(pid), actions=actions, writes=changes)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=ROOT)
    android = parser.parse_args().android_root.resolve() / "output/kmp-season-play/android"
    rows, trace = ORACLE["series"]()
    compare("Independent oracle", rows, json.loads(FIXTURE.read_text()))
    report = dict(common=shared(), reference=reference(trace), devices={})
    recordings = {}
    for device in ("phone", "pad", "android"):
        folder = android if device == "android" else OUT / "apple"
        values = host(device, folder, rows, trace)
        report["devices"][device] = values
        path = folder / ("trace.json" if device == "android" else f"{device}-trace.json")
        require(digest(path) == values["trace"], device + " trace changed")
        recordings[device] = json.loads(path.read_text())
        print(f"{device}: {len(trace)} operations, {len(rows)} stages, both saved records matched")
    (OUT / "comparison.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    template = SCRIPT.with_name("match-review.html").read_text()
    (OUT / "review.html").write_text(template.replace("__ACTUAL_TRACES__", json.dumps(recordings)))


if __name__ == "__main__":
    main()
