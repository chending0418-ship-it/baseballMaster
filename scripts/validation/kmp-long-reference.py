#!/usr/bin/env python3
"""F07. Compare exactly one synthetic match with two prebuilt local JVM artifacts."""
import argparse
import collections
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-season-play"
SERIES = ROOT / "contracts/season-play/series.json"
JAVA_SOURCE = Path(__file__).with_suffix(".java")
ANDROID = ROOT.parent / "baseball-scorekeeper-android/output/kmp-d/android/build/core/libs/core.jar"
KMP = OUT / "libs/scoring-engine-jvm.jar"
CACHE = ROOT / "output/cache/kmp-gradle/caches/modules-2/files-2.1"


def opening(header):
    """Decode lineup and assignments from the request, independent of the KMP constructor."""
    game = dict(id=header["gameID"], ourTeamID="away", rules=header["rules"],
                createdAt=header["createdAt"], updatedAt=header["createdAt"])
    positions = header["positions"]
    for side in ("away", "home"):
        ids = header[side]
        game[side] = dict(id=side, name=side, players=[
            dict(id=pid, name=pid, number=str(i+1), position=positions[i] if i < len(positions) else 0)
            for i, pid in enumerate(ids)
        ])
        game[side+"Order"] = ids[:len(positions)]
        game[side+"Positions"] = dict(zip(positions, ids))
        game[side+"PitcherID"] = ids[positions.index(1)]
        game[side+"RunsByInning"] = [0] * header["rules"]["innings"]
    return game


def artifact(cache, group, name, version):
    matches = sorted((cache / group / name / version).glob(f"*/{name}-{version}.jar"))
    if len(matches) != 1:
        raise ValueError(f"Expected one locally cached {name} {version} under {cache}")
    return matches[0]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-jar", type=Path, default=ANDROID)
    parser.add_argument("--kmp-jar", type=Path, default=KMP)
    parser.add_argument("--cache", type=Path, default=CACHE)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--protection-only", action="store_true",
                      help="Run four pitches and three fault probes under a read-only macOS sandbox")
    mode.add_argument("--parity-only", action="store_true",
                      help="Check an updated JAR without timing it or replacing the measured report")
    parser.add_argument("--jdk", type=Path,
                        default=os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
    args = parser.parse_args()
    raw_series = SERIES.read_bytes()
    series = json.loads(raw_series)
    requests = [group["request"] for group in series]
    operations = [op for request in requests for op in request["steps"]]
    if len(requests) != 13 or len(operations) != 305 or len({op["id"] for op in operations}) != 305:
        raise ValueError("Expected the fixed 13-batch, 305-operation series")
    payload = json.dumps(opening(requests[0]["opening"])) + "\n" + json.dumps(series, ensure_ascii=False) + "\n"
    dependencies = [
        artifact(args.cache, "org.jetbrains.kotlin", "kotlin-stdlib", "2.5.0"),
        artifact(args.cache, "org.jetbrains.kotlinx", "kotlinx-serialization-json-jvm", "1.9.0"),
        artifact(args.cache, "org.jetbrains.kotlinx", "kotlinx-serialization-core-jvm", "1.9.0"),
    ]
    java = args.jdk / "bin/java"
    compiler = args.jdk / "bin/javac"
    if not java.is_file() or not compiler.is_file():
        raise ValueError("Set --jdk to a JDK 17+ installation")
    version = subprocess.run([java, "-version"], capture_output=True, check=True, text=True).stderr.splitlines()[0]
    OUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT, prefix="reference-") as directory:
        # Use stable copies in case another task regenerates a JAR while this bounded comparison runs.
        folder = Path(directory)
        jars = [Path(shutil.copyfile(source, folder / name)) for name, source in
                (("android.jar", args.android_jar), ("kmp.jar", args.kmp_jar))]
        hashes = {SERIES.name: hashlib.sha256(raw_series).hexdigest()}
        hashes.update({path.name: sha(path) for path in [*jars, *dependencies]})
        cp = os.pathsep.join(map(str, [folder, *jars, *dependencies]))
        subprocess.run([compiler, "-encoding", "UTF-8", "-proc:none", "-classpath", cp, "-d", folder,
                        JAVA_SOURCE], check=True, timeout=45)
        command = [java, "-Xmx768m", "-XX:-UsePerfData", "-classpath", cp, "LongReference"]
        if args.protection_only:
            policy = "(version 1) (allow default) (deny network*) (deny file-write*)"
            command = ["/usr/bin/sandbox-exec", "-p", policy, *command, folder / "write-probe"]
        elif args.parity_only:
            command.append("--parity-only")
        result = subprocess.run(command,
                                input=payload, stdout=subprocess.PIPE, encoding="utf-8", check=True, timeout=180)
    if args.protection_only:
        status = dict(sha256=hashes, java=version, sandbox=policy, writeDenied=True,
                      originalPitches=4, statePreservedAfter=json.loads(result.stdout))
        target = OUT / "reference-protection.json"
        target.write_text(json.dumps(status, indent=2) + "\n")
        print(f"{target} checked sandbox write denial and three rejected changes without modifying either state")
        return
    rows = [json.loads(line) for line in result.stdout.splitlines()]
    measured = {} if args.parity_only else rows.pop()
    if len(rows) != 306 or [row.get("id") for row in rows[1:]] != [op["id"] for op in operations]:
        raise ValueError("Missing or out-of-order steps")
    if any(row["step"] != i or row["frame"]["revision"] != i for i, row in enumerate(rows)):
        raise ValueError("Revision mismatch")
    report = dict(schema=1, sha256=hashes, java=version, machine=platform.machine(),
                  runs=1, batches=len(series), openingStates=1, operations=len(operations),
                  actions=collections.Counter(op["action"] for op in operations), measurements=measured,
                  differences=[], steps=rows)
    target = OUT / ("reference-parity.json" if args.parity_only else "reference.json")
    target.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(f"{target} matched opening, {len(operations)} actions, {len(requests)} checkpoints")
    print(f"Actions {dict(report['actions'])}")
    if measured:
        print(f"Timed direct calls in one run, ms { {k:round(v/1e6, 3) for k,v in measured.items()} }")


if __name__ == "__main__":
    try:
        main()
    except (OSError, KeyError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"Long reference check failed: {error}")
