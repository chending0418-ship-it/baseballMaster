#!/usr/bin/env python3
"""Verify individual D07 test markers against the pinned native fixtures on both runtimes."""
import argparse
import collections
import contextlib
import io
import json
from pathlib import Path
import re
import runpy
import sys
import xml.etree.ElementTree as ET


BASELINE = runpy.run_path(str(Path(__file__).with_name("verify-scoring-baseline.py")))
CASE_NAMES = {
    "A": "passed-error old-entries remove-throw",
    "B": "hit-value",
    "C01": "loose-out inherited",
    "C02": "forced-walk change-owner remove-extra",
    "C03": "missed-strike eligibility",
    "C04": "dropped-steal steal-error",
    "C05": "double-steal",
    "C06": "rundown wrong-runner",
    "C06b": "pickoff pending last-pitch reassign terminal",
    "C07": "relay-tag invalid-legs bottom-half",
    "C08": "shared-error order",
    "C09": "broken-double old-rbi",
    "C10": "sacrifice",
    "C11": "award",
    "C12": "interference",
    "C13": "each-touch appeal force before-first winning-tag timing",
    "C14": "winning-distance old-correction home-run",
    "D06": "run-cap cap-walkoff extra placement clock reopen",
    "invalid": "incompatible",
}
CASES = {(group, name) for group, names in CASE_NAMES.items() for name in names.split()}
STEP = re.compile(r"BM_PARITY\|(\w+)\|([\w.-]+)\|([0-9]+)\|([0-9]+)\|([0-9a-f]{8})$")
CASE = re.compile(r"BM_CASE\|(\w+)\|([\w-]+)\|ok$")


def checksum(value):
    """FNV-1a over sorted compact JSON. The KMP tests first assert complete structural equality."""
    data = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
    result = 2166136261
    for byte in data:
        result = ((result ^ byte) * 16777619) & 0xffffffff
    return len(value), f"{result:08x}"


def pinned_steps():
    with contextlib.redirect_stdout(io.StringIO()):
        BASELINE["check_inventory"]()
    steps = {}
    load = BASELINE["load"]
    for group in BASELINE["COUNTS"]:
        folder = BASELINE["PARITY"] / group
        for file in load(folder / "manifest.json")["files"]:
            row = load(folder / file["path"])
            for index, state in enumerate([row["initial"], *(s["expected"] for s in row["steps"])]):
                steps[group or "pitch", file["path"], index] = checksum(state)
    for row in load(BASELINE["EXCHANGE"] / "same-play-cases.json")["cases"]:
        for index, key in enumerate(("before", "expected")):
            steps["same", row["case"], index] = checksum(row[key])
    if len(steps) != 598 + 27 + 20:
        raise ValueError("Missing fixture state or duplicate case ID")
    return steps


def evidence(source, runtime):
    if source.is_dir() or source.suffix == ".xml":
        if runtime != "jvm":
            raise ValueError("Expected Kotlin/Native test executable stdout under --native")
        files = sorted(source.glob("*.xml")) if source.is_dir() else [source]
        if not files:
            raise ValueError(f"No JUnit XML reports under {source}")
        for file in files:
            suite = ET.parse(file)
            for tag in ("failure", "error", "skipped"):
                if suite.find(f".//{tag}") is not None:
                    raise ValueError(f"{tag} in {file}")
            for out in suite.iter("system-out"):
                yield from (out.text or "").splitlines()
    else:
        log = source.read_text(encoding="utf-8")
        if "BUILD FAILED" in log or re.search(r"\[\s*FAILED\s*\]", log):
            raise ValueError(f"Failed test run in {source}")
        if runtime == "native":
            if not re.search(r"\[\s*PASSED\s*\] [1-9][0-9]* tests?", log):
                raise ValueError(f"No Kotlin/Native completion marker in {source}")
        elif "BUILD SUCCESSFUL" not in log:
            raise ValueError(f"No successful Gradle completion marker in {source}")
        yield from log.splitlines()


def verify(source, expected, runtime):
    seen, cases = {}, set()
    for line in evidence(source, runtime):
        raw = line.strip()
        marker = STEP.fullmatch(raw)
        if marker:
            group, case, step, fields, digest = marker.groups()
            key = group, case, int(step)
            if key in seen:
                raise ValueError(f"{source} duplicate step {key}")
            seen[key] = int(fields), digest
            if expected.get(key) != seen[key]:
                raise ValueError(f"{source} {key} expected {expected.get(key)}, got {seen[key]}")
            continue
        marker = CASE.fullmatch(raw)
        if marker:
            key = marker.groups()
            if key not in CASES or key in cases:
                raise ValueError(f"{source} unexpected or duplicate rule test {key}")
            cases.add(key)
        elif "BM_PARITY|" in raw or "BM_CASE|" in raw:
            raise ValueError(f"{source} invalid evidence marker {raw[:180]}")
    for noun, missing in (("states", expected.keys() - seen.keys()), ("rules", CASES - cases)):
        if missing:
            raise ValueError(f"{source} missing {len(missing)} {noun}, first {sorted(missing)[:4]}")
    return seen, cases


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jvm", type=Path, help="Gradle stdout log or JUnit XML report directory")
    parser.add_argument("--native", type=Path, help="Kotlin/Native stdout log")
    parser.add_argument("--output", type=Path, help="Write verified evidence to this JSON file")
    parser.add_argument("--fixtures-only", action="store_true", help="Verify the reference only, no KMP claim")
    args = parser.parse_args()
    if args.fixtures_only:
        if args.jvm or args.native or args.output:
            parser.error("--fixtures-only is a standalone inventory check")
    elif not args.jvm or not args.native or args.jvm.resolve() == args.native.resolve():
        parser.error("Expected distinct --jvm and --native test outputs")
    expected = pinned_steps()
    counts = collections.Counter(group for group, _, _ in expected)
    print(f"Pinned snapshot counts {dict(counts)}, {len(CASES)} required rule tests")
    if args.fixtures_only:
        print("No engine output checked.")
        return
    report = {"schema": 1, "baselineIndexSha256": BASELINE["INDEX"], "snapshotCounts": counts}
    for name, source in (("jvm", args.jvm), ("native", args.native)):
        seen, cases = verify(source, expected, name)
        report[name] = {"checkedSnapshots": len(seen), "checkedRuleTests": len(cases)}
        print(f"{name} matched all {len(seen)} snapshots and {len(cases)} rule tests")
    if args.output:
        if args.output.resolve() in {args.jvm.resolve(), args.native.resolve()}:
            parser.error("Evidence output must be separate from the test logs")
        # Both complete observed sets had to match the same independent references.
        report["differences"] = []
        report["snapshots"] = [
            {"group": g, "case": c, "step": i, "fields": n, "fnv1a32": digest}
            for (g, c, i), (n, digest) in sorted(seen.items())
        ]
        report["rules"] = {g: sorted(name for group, name in cases if g == group) for g in CASE_NAMES}
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except (KeyError, TypeError, OSError, ValueError, ET.ParseError) as error:
        sys.exit(f"Pitch parity failed: {error}")
