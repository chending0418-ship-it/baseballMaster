#!/usr/bin/env python3
"""Link the two directions of the native backup tests to their actual local input and return files."""
import argparse
import json
from pathlib import Path
import re
import runpy

HERE = Path(__file__).resolve()
ROOT = HERE.parents[2]
OUT = ROOT / "output/kmp-g"
APPLE = OUT / "apple"
D = runpy.run_path(str(HERE.with_name("compare-pitches.py")))
require, hashes, digest, suite_count = (D[n] for n in ("require", "hashes", "digest", "suite_count"))


def suites(folder, minimum):
    values = suite_count(folder)
    require(sum(values.values()) >= minimum, f"Incomplete suite {folder}")
    return values


def android_tests(g, mode, count, paired=None):
    manifest = g / f"{mode}-inputs.txt"
    require(manifest.read_bytes() == (g / f"{mode}-end-inputs.txt").read_bytes(), f"Changed during {mode}")
    inputs = hashes(manifest, g.parents[1])
    require(digest(ROOT / "output/kmp-season-play/libs/scoring-engine-jvm.jar") in inputs.values(), mode)
    tests = suites(g / f"{mode}-tests", count)
    result = dict(manifest=digest(manifest), tests=tests)
    if paired and paired != g:
        # A separate extra test can be added/changed after a handoff. Never
        # pair an older reply with changes in any implementation or executed test.
        archived = paired / manifest.name
        require(archived.read_bytes() == (paired / f"{mode}-end-inputs.txt").read_bytes(), mode)
        require(suites(paired / f"{mode}-tests", count) == tests, "Different exchange suites")
        original = {}
        for line in archived.read_text().splitlines():
            sha, file = line.split(maxsplit=1)
            path = str(g.parents[1] / file)
            if inputs.get(path) != sha:
                require(file == "android/app/src/seasonPlayTest/kotlin/cc/baseballmaster/scorekeeper/ReturnedSelectionTest.kt"
                        and "cc.baseballmaster.scorekeeper.ReturnedSelectionTest" not in tests
                        and digest(paired / Path(file).name) == sha, f"Unmatched original {file}")
            original[path] = sha
        require(original.keys() == inputs.keys(), "Unmatched exchange inputs")
        result["pairedManifest"] = digest(archived)
    return result


def sessions(directory, android):
    inputs = directory / "inputs.txt"
    require(inputs.read_bytes() == (directory / "end-inputs.txt").read_bytes(), "Swift inputs changed")
    hashes(inputs, android)
    values = suites(directory / "tests", 3)
    for name in ("AppleSwiftWireReturnTest", "AppleCommandStateReturnTest", "AppleSwiftSessionTest"):
        require(values.get("cc.baseballmaster.core." + name, 0) >= 1, name)
    for kind, size in (("codable", 5), ("scenario", 99)):
        cases = json.loads((directory / kind / "results.json").read_text())
        require(len(cases) == size and all(row["passed"] is True for row in cases), kind)
    summary = json.loads((directory / "sessions/results.json").read_text())
    results = summary["results"]
    require(len(results) == 109 and all(row["passed"] is True for row in results), "Swift sessions")
    require(summary["frames"] == sum(row["frames"] for row in results) == 598, "Session frames")
    exceptions = summary["knownSourceReplayDifferences"]
    require(len(exceptions) == 1 and exceptions[0]["fixture"] ==
            "history/history-lineup-after-missed-pitcher-scoring.json" and
            exceptions[0]["frame"] == "3 historyInsert" and
            sorted(exceptions[0]["fields"]) == ["homeOrder", "pitcherID", "pitching"], "Review source discrepancy")
    require(summary["sourceImportChecks"] == summary["kotlinJournalChecks"] == 487, "Source imports")
    changed = summary["earnedRunV1Expectations"]
    require(len(changed) == 14 and len({c["fixture"] for c in changed}) == 6, "Expected explicit v1 differences")
    return dict(manifest=digest(inputs), tests=values, codable=5, scenarios=99, sessions=len(results),
                frames=summary["frames"], imports=summary["sourceImportChecks"], versionedFields=len(changed),
                protected=[{k: row[k] for k in ("fixture", "frame", "fields")} for row in exceptions])


def apple_files(name, count):
    log = APPLE / (name + ".log")
    text = log.read_text(errors="replace")
    require("** TEST EXECUTE SUCCEEDED **" in text and
            f"Executed {count} tests, with 0 failures" in text and " skipped (" not in text, name)
    if name.endswith("-return"):
        for suffix in ("bmbackup", "bmandroid"):
            require("BM_SWING swing-replied." + suffix + " received=6 continued=7 corrections=1" in text, name)
    else:
        require("BM_RECOVERY teamLinks=1 cups=1 games=3" in text and "BM_WRITER " in text, name)
    receipt = APPLE / (name + "-incoming/inputs.json")
    files = json.loads(receipt.read_text())
    for key, data in files.items():
        require(digest(Path(data["input"])) == data["sha256"], f"Changed input {name}/{key}")
    return {Path(data["input"]): data["sha256"] for data in files.values()}


def pair(g, paired, device, first):
    trials = android_tests(g, device, 14, paired)
    sent = apple_files(device, 127)
    require(len(sent) >= 28 and first.items() >= {str(k): v for k, v in sent.items()
            if g / "exchange" in k.parents}.items(), device + " initial archive")
    root = OUT / "exchange" / device
    sealed = json.loads((root / "checksums.json").read_text())
    require(len(sealed) == 22 and all(digest(root / file) == sha for file, sha in sealed.items()), device)
    inputs = hashes(paired / f"{device}-apple-inputs.txt", g.parents[1])
    require(inputs == hashes(g / f"{device}-apple-inputs.txt", g.parents[1]), "Different Apple source")
    from_apple = {Path(k).name: v for k, v in inputs.items() if Path(k).parent == root}
    require(len(from_apple) == 8 and sealed.items() >= from_apple.items(), "Android Apple inputs " + device)
    outputs = hashes(paired / f"{device}-returns.txt", g.parents[1])
    hashes(g / f"{device}-returns.txt", g.parents[1])
    back = apple_files(device + "-return", 5)
    originals = {p.name: sha for p, sha in back.items() if p.parent == root}
    replies = {str(p): sha for p, sha in back.items() if p.parent == g / "exchange" / device}
    require(len(originals) == 7 and sealed.items() >= originals.items(), "Original pair " + device)
    require(len(replies) == 13 and outputs.items() >= replies.items() and len(back) == 20, "Return pair " + device)
    trials.update(appleTests=127, appleReturnTests=5, appleExported=len(sealed), androidRead=len(from_apple),
                  received={Path(k).name: v for k, v in replies.items()}, appleOriginals=originals)
    return trials


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=ROOT.parent / "baseball-scorekeeper-android")
    parser.add_argument("--swift-results", type=Path, required=True, help="Completed verify-swift-returns.sh folder")
    parser.add_argument("--paired-root", type=Path, help="Original receipts if a later regression ran separately")
    args = parser.parse_args()
    android = args.android_root.resolve()
    g = android / "output/kmp-g"
    for path, sha in json.loads((APPLE / "inputs.json").read_text()).items():
        require(digest(ROOT / path) == sha, f"Apple changes in {path}")
    paired = args.paired_root.resolve() if args.paired_root else g
    baseline = android_tests(g, "baseline", 204, paired)
    snapshot = paired / "exchange-apple-inputs.txt"
    if snapshot.is_file():
        first = hashes(snapshot, g / "exchange")
    else:
        first = {str(f): digest(f) for f in (g / "exchange").rglob("*") if f.is_file()}
    report = dict(android=baseline, appleInputs=digest(APPLE / "inputs.json"), loopback=suites(OUT / "loopback", 78),
                  swift=sessions(args.swift_results.resolve(), android))
    for device in ("phone", "pad"):
        report[device] = pair(g, paired, device, first)
        print(f"{device}: 127 + 5 Apple, 14 Android, 13 matching replies")
    report["after"] = android_tests(g, "after", 3)
    hashes(g / "after-apple-inputs.txt", g.parents[1])
    after = (g / "after-tests/TEST-cc.baseballmaster.scorekeeper.ReturnedSelectionTest.xml").read_text()
    selected = re.findall(r"BM_RETURN (\S+) .*?duplicate=ignored", after)
    expected = {f"{device}/{source}/{kind}" for device in ("phone", "pad") for kind in ("current", "whole")
                for source in ("native", "ios-resumed", "ios-e9", "ios-e9-corrected", "ios-seasons",
                               "ipad-seasons", "apple-return")}
    require(len(selected) == len(expected) and set(selected) == expected, "Missing original-library checks")
    report["after"]["selections"] = sorted(selected)
    (OUT / "comparison.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    print("204 Android, 78 local service tests, 109 sessions, 1 protected source replay difference")


if __name__ == "__main__":
    main()
