#!/usr/bin/env python3
"""H02/H05. Open copies across runtimes, check the next pitch and rehearse local notifications."""
import argparse
import json
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

SCRIPT = Path(__file__).resolve()
LONG = runpy.run_path(str(SCRIPT.with_name("kmp-long-reference.py")))
VERIFY = runpy.run_path(str(SCRIPT.parents[1] / "kmp/compare-season-play.py"))
OUT, JAR, FRAMEWORK = [VERIFY[key] for key in ("OUT", "JAR", "FRAMEWORK")]
require, compare, digest, record = [VERIFY[key] for key in ("require", "compare", "digest", "record")]
ROWS, TRACE = VERIFY["ORACLE"]["series"]()
STEPS = [op for row in ROWS for op in row["request"]["steps"]]
HEADER = ROWS[0]["request"]["opening"]
ACCESS = dict(writer="scorer", epoch=2, allowNew=False, canWrite=True)
ID = HEADER["gameID"]
STORE = LONG["ROOT"] / "BaseballMaster/MatchLab/OfflineTrialStore.swift"


def run(*args):
    return subprocess.run(list(map(str, args)), check=True, stdout=subprocess.PIPE,
                          encoding="utf-8", timeout=180).stdout.strip()


def readers(tmp, args):
    artifact = LONG["artifact"]
    libraries = [
        artifact(args.cache, "org.jetbrains.kotlin", "kotlin-stdlib", "2.5.0"),
        artifact(args.cache, "org.jetbrains.kotlinx", "kotlinx-serialization-json-jvm", "1.9.0"),
        artifact(args.cache, "org.jetbrains.kotlinx", "kotlinx-serialization-core-jvm", "1.9.0")
    ]
    cp = os.pathsep.join(map(str, [tmp, JAR, *libraries]))
    run(args.jdk / "bin/javac", "-encoding", "UTF-8", "-proc:none", "-classpath", cp, "-d", tmp,
        SCRIPT.with_suffix(".java"))
    jvm = [args.jdk / "bin/java", "-Xmx384m", "-cp", cp, "RecoveryReader"]
    swift = tmp / "RecoveryReader"
    run("xcrun", "--sdk", "iphonesimulator", "swiftc", "-target", "arm64-apple-ios17.0-simulator",
        "-sdk", run("xcrun", "--sdk", "iphonesimulator", "--show-sdk-path"),
        "-F", FRAMEWORK.parents[1], "-framework", "ScoringKit", "-o", swift, STORE, SCRIPT.with_suffix(".swift"))
    return jvm, swift


def execute(tmp, command, requests):
    path = tmp / "requests"
    path.write_text("".join(kind + json.dumps(value, ensure_ascii=False, separators=(",", ":")) + "\n"
                            for kind, value in requests))
    response = [json.loads(line) for line in run(*command, path).splitlines()]
    require(len(response) == len(requests), "Reader response mismatch")
    return response


def rehearse(tmp, command, label, first, last):
    def checked(path, n):
        before = record(path, dict(format=1, header=HEADER, steps=STEPS[:n]))
        return before, path.read_text()

    before, saved = checked(first, 122)
    end, final = checked(last, 305)
    route = dict(version=1, source="local", new=False, gameID=ID, reader=1, switches={}, record=saved, canWrite=True)
    opening = dict(version=1, gameID=ID, revision=122, access=ACCESS, record=saved, steps=[STEPS[122]])
    requests = [("R", route), ("R", dict(route, reader=0)), ("R", dict(route, source="shared")),
                ("R", dict(route, record=saved[:-1])), ("R", dict(route, gameID="other")),
                ("E", dict(opening, preview=True)), ("E", opening),
                ("E", dict(opening, revision=305, steps=[], record=final))]
    valid, old, shared, damaged, foreign, preview, next_ball, complete = execute(tmp, command, requests)
    compare(label + ".writers", ["kmp-local"] + ["protected"] * 4,
            [r["writer"] for r in (valid, old, shared, damaged, foreign)])
    require(preview["preview"] and "record" not in preview, "Preview leaked a record")
    compare(label + ".preview", [TRACE[122]], preview["trace"])
    compare(label + ".next", [TRACE[122]], next_ball["trace"])
    compare(label + ".final", ROWS[-1]["expected"], complete["result"])
    require(complete["record"] == final and complete["trace"] == [], "Terminal state was changed")
    check = dict(current=saved, candidate=next_ball, access=ACCESS)
    changed = dict(check, access=dict(ACCESS, epoch=3))
    replay = dict(check, current=next_ball["record"])
    cancel, revoked, allow, retry = execute(tmp, command, [
        ("C", dict(check, candidate=preview)), ("C", changed), ("C", check), ("C", replay)])
    require(not cancel["ok"] and not revoked["ok"] and revoked["error"] == "ACCESS_DENIED", label)
    compare(label + ".commit", dict(ok=True, write=True), allow)
    compare(label + ".retry", dict(ok=True, write=False), retry)

    # Local rehearsal only. Re-read the committed copy in a fresh engine before
    # delivering a score to a disposable receiver. Skip previews and duplicate acks.
    document = tmp / "private-copy"
    document.write_text(saved)
    notices = {}
    for permission, fail_write in [(cancel, False), (revoked, False), (allow, True), (allow, False), (retry, False)]:
        if not permission.get("write") or fail_write:
            continue
        staging = tmp / "next"
        staging.write_text(next_ball["record"])
        staging.replace(document)
        record(document, dict(format=1, header=HEADER, steps=STEPS[:123]))
        restored, = execute(tmp, command, [("E", dict(opening, record=document.read_text(), revision=123, steps=[]))])
        compare(label + ".committed", next_ball["result"], restored["result"])
        key = (restored["gameID"], restored["result"]["revision"])
        require(key not in notices, "Duplicate announcement")
        notices[key] = restored["result"]
    require(len(notices) == 1 and digest(first) == before and digest(last) == end, "Changed original")
    return dict(checkpoint=before, final=end, oldReader=old["writer"], mismatch=foreign["writer"],
                restoredPitches=complete["result"]["pitches"], next=notices[(ID, 123)],
                offlineNotifications=len(notices), recordSHA=digest(document))


def single_writes(tmp, command, name):
    destination = tmp / (name + "-single.record")
    requests = []
    for index, step in enumerate(STEPS):
        row = dict(version=1, gameID=ID, access=dict(ACCESS, allowNew=index < 122),
                   revision=index, steps=[step])
        if not index:
            row["opening"] = HEADER
        requests.append(row)
    restart = dict(requests[122], steps=[])
    pids = []
    for start, end, actions in [(0, 122, requests[:122]), (122, 305, [restart, *requests[122:]])]:
        payload = dict(requests=actions, path=str(destination))
        receipt, = execute(tmp, command, [("P", payload)])
        compare(name + ".notifications", TRACE[start:end], receipt["notifications"])
        compare(name + ".writes", end - start, receipt["writes"])
        pids.append(receipt["pid"])
        record(destination, dict(format=1, header=HEADER, steps=STEPS[:end]))
        original = OUT / "apple" / (name + ("-120.record" if end == 122 else "-final.record"))
        require(digest(destination) == digest(original), name + " single/batch mismatch")
    require(pids[0] != pids[1], name + " same process")
    print(f"{name}: 305 atomic commits, 305 duplicate acks ignored, 305 local notices, identical record", flush=True)
    return dict(pids=pids, writes=305, duplicateAcks=305, notifications=305, final=digest(destination))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=LONG["ROOT"])
    parser.add_argument("--cache", type=Path, default=LONG["CACHE"])
    parser.add_argument("--jdk", type=Path,
                        default=os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
    parser.add_argument("--runtime", default="26-2")
    args = parser.parse_args()
    android = args.android_root.resolve() / "output/kmp-season-play/android"
    apple = OUT / "apple"
    files = [JAR, FRAMEWORK, STORE, SCRIPT, SCRIPT.with_suffix(".java"), SCRIPT.with_suffix(".swift")]
    sources = {file.name: digest(file) for file in files}
    results, individual = {}, {}
    with tempfile.TemporaryDirectory(prefix="recovery-", dir=OUT) as directory:
        tmp = Path(directory)
        jvm, swift = readers(tmp, args)
        for name in ("phone", "pad"):
            results[name] = rehearse(tmp, jvm, name, apple / f"{name}-120.record", apple / f"{name}-final.record")
            print(f"{name} to JVM: restored at 120, one notification for pitch 121, final checked", flush=True)
        models = runpy.run_path(str(SCRIPT.with_name("kmp-apple-pitches.py")))["MODELS"]
        for name, model in models.items():
            device = run("xcrun", "simctl", "create", f"BM-Recovery-{os.getpid()}",
                         "com.apple.CoreSimulator.SimDeviceType." + model,
                         "com.apple.CoreSimulator.SimRuntime.iOS-" + args.runtime)
            try:
                run("xcrun", "simctl", "boot", device)
                command = ["xcrun", "simctl", "spawn", device, swift]
                if name == "phone":
                    results["android"] = rehearse(tmp, command, "android", android / "start.record", android / "resume.record")
                    print("Android to Swift: restored at 120, one notification for pitch 121, final checked", flush=True)
                individual[name] = single_writes(tmp, command, name)
            finally:
                subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
                run("xcrun", "simctl", "delete", device)
    compare("reader binaries", sources, {file.name: digest(file) for file in files})
    report = dict(inputs=sources, devices=results, individual=individual)
    (OUT / "recovery.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
