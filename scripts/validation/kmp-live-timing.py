#!/usr/bin/env python3
"""Compare on-disk scoring in two Release simulator apps. No private games or existing devices.

    python3 scripts/validation/kmp-live-timing.py --baseline d05ccb4
    python3 scripts/validation/kmp-live-timing.py --kmp-pair --baseline 54ecd95 --build-only
    python3 scripts/validation/kmp-live-timing.py --baseline 54ecd95 --build-only \
        --overlay BaseballMaster/PersistenceController.swift --overlay BaseballMaster/UpgradeProtection.swift
    python3 scripts/validation/kmp-live-timing.py --built <output-directory> --model phone
    python3 scripts/validation/kmp-live-timing.py --built <output-directory> --model phone --candidate-first

Use --compare-with <old timing directory> to re-run both archived applications
alongside current HEAD on each device. This requires an identical probe and Xcode.
The source trees are git archives kept in ignored output. Only XCTest sources in
those copies are replaced. The regular post-integration Xcode phase loads the current
shared rule from the repository root, so HEAD must have the same engine as the working tree.
With --overlay, both app targets start from the pinned KMP baseline. Copy only the named
Swift sources into the second export. Unrelated in-progress changes stay out of both builds.
"""
import argparse
from hashlib import sha256
import json
import math
from pathlib import Path
import plistlib
import shutil
import statistics
import subprocess
import time
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
PROBE = Path(__file__).with_name("LiveScoreTiming.swift")
MODELS = {"phone": "iPhone-17-Pro", "pad": "iPad-Pro-11-inch-M5-12GB"}
TEST = "-only-testing:BaseballMasterTests/LiveScoreTiming/testSavedMatch"
ORDER = ("before", "after", "after", "before")
CANDIDATE_FIRST = ("after", "before", "before", "after")


def checked(cmd):
    return subprocess.check_output(cmd, cwd=ROOT, text=True).strip()


def run(cmd, log):
    print(log, flush=True)
    with log.open("w") as stream:
        process = subprocess.run(cmd, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    if process.returncode:
        raise RuntimeError(f"See {log}")
    return log.read_text(errors="replace")


def build(out, label, commit, *, live_expected=None, overlay=(), overlay_root=ROOT):
    path = out / label
    path.mkdir()
    source = path / "source"
    source.mkdir()
    sources = ["BaseballMaster", "BaseballMaster.xcodeproj", "BaseballMasterTests",
               "BaseballMasterUITests", "contracts/fixtures"]
    for fixtures in ("contracts/statistics-c", "contracts/scoring-ab"):
        if checked(["git", "ls-tree", "--name-only", commit, "--", fixtures]):
            sources.append(fixtures)
    with subprocess.Popen(["git", "archive", commit, *sources],
                          stdout=subprocess.PIPE, cwd=ROOT) as archive:
        subprocess.run(["tar", "-x", "-C", source], stdin=archive.stdout, check=True)
        if archive.wait():
            raise RuntimeError("Cannot export application sources")
    changes = {}
    for relative in overlay:
        target = source / relative
        if (not Path(relative).parts or Path(relative).is_absolute() or ".." in Path(relative).parts
                or Path(relative).parts[0] != "BaseballMaster" or target.suffix != ".swift"
                or not target.is_file() or not target.resolve().is_relative_to(source.resolve())):
            raise ValueError(f"Expected a tracked application Swift source, got {relative}")
        data = (overlay_root / relative).read_bytes()
        target.write_bytes(data)
        changes[relative] = sha256(data).hexdigest()
    # Skip compiling the extensive suite twice, retaining the original target and host.
    for swift in (source / "BaseballMasterTests").rglob("*.swift"):
        swift.write_text("")
    shutil.copyfile(PROBE, source / "BaseballMasterTests/GameStoreTests.swift")
    run(["xcodebuild", "-project", source / "BaseballMaster.xcodeproj", "-scheme", "BaseballMaster",
         "-configuration", "Release", "-destination", "generic/platform=iOS Simulator",
         "-derivedDataPath", path / "DerivedData", "-jobs", "2", "ARCHS=arm64", "ENABLE_TESTABILITY=YES",
         "COMPILER_INDEX_STORE_ENABLE=NO", TEST, "build-for-testing"], path / "build.log")
    products = path / "DerivedData/Build/Products"
    manifest, = products.glob("BaseballMaster_iphonesimulator*.xctestrun")
    binary = (products / "Release-iphonesimulator/BaseballMaster.app/BaseballMaster").read_bytes()
    live = b"ScoringKitLiveScoring" in binary
    if live != (label == "after" if live_expected is None else live_expected):
        raise RuntimeError("Unexpected engine in benchmark app")
    return dict(commit=commit, sha256=sha256(binary).hexdigest(), live=live,
                overlay=changes, manifest=str(manifest.relative_to(out)))


def stats(ns):
    ms = sorted(v / 1e6 for v in ns)
    return dict(n=len(ms), median=statistics.median(ms), p95=ms[math.ceil(len(ms)*.95)-1],
                max=max(ms), over16ms=sum(v > 16.667 for v in ms))


def import_pair(out, previous, binaries):
    old = json.loads((previous / "inputs.json").read_text())
    validate_inputs(previous, old)
    if old["xcode"] != binaries["xcode"] or "legacy" in old:
        raise RuntimeError("A matching two-build comparison is required")
    for prior, label in (("before", "legacy"), ("after", "before")):
        src = previous / old[prior]["manifest"]
        dst = out / label / "DerivedData/Build/Products"
        shutil.copytree(src.parent, dst, symlinks=True)
        binaries[label] = dict(old[prior], manifest=str((dst / src.name).relative_to(out)))


def labels(binaries):
    return ("legacy", "before", "after") if "legacy" in binaries else ("before", "after")


def validate_inputs(out, binaries):
    if sha256(PROBE.read_bytes()).hexdigest() != binaries["probe"]:
        raise RuntimeError("The timing probe changed. Rebuild both applications.")
    if binaries.get("kmp_pair") and checked(["xcodebuild", "-version"]) != binaries["xcode"]:
        raise RuntimeError("Use the Xcode version that built the KMP pair.")
    frameworks = set()
    for label in labels(binaries):
        info = binaries[label]
        manifest = (out / info["manifest"]).resolve(strict=True)
        products = (out / label / "DerivedData/Build/Products").resolve(strict=True)
        if manifest.parent != products or manifest.suffix != ".xctestrun":
            raise RuntimeError(f"Unexpected {label} test manifest")
        binary = (products / "Release-iphonesimulator/BaseballMaster.app/BaseballMaster").read_bytes()
        expected = label == "after" or (label == "before" and ("legacy" in binaries or binaries.get("kmp_pair", False)))
        if sha256(binary).hexdigest() != info["sha256"] or (b"ScoringKitLiveScoring" in binary) != expected:
            raise RuntimeError(f"Unexpected {label} scoring binary")
        if binaries.get("kmp_pair"):
            kit = products / "Release-iphonesimulator/ScoringKit.framework/ScoringKit"
            frameworks.add(sha256(kit.read_bytes()).hexdigest())
            source = out / label / "source"
            if ((info["overlay"] and info["commit"] != binaries["before"]["commit"]) or not info["live"]
                    or (source / "BaseballMasterTests/GameStoreTests.swift").read_bytes() != PROBE.read_bytes()):
                raise RuntimeError(f"Unexpected {label} KMP comparison inputs")
            for relative, digest in info["overlay"].items():
                if sha256((source / relative).read_bytes()).hexdigest() != digest:
                    raise RuntimeError(f"Changed archived source: {relative}")
    if binaries.get("kmp_pair") and len(frameworks) != 1:
        raise RuntimeError("The KMP pair did not use identical ScoringKit builds.")


def measure(out, model, binaries, order):
    dest = out / (model + "-" + uuid4().hex[:6])
    dest.mkdir()
    device = checked(["xcrun", "simctl", "create", "BM-Timing-" + dest.name,
                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[model],
                      "com.apple.CoreSimulator.SimRuntime.iOS-26-2"])
    samples = []
    try:
        run(["xcrun", "simctl", "bootstatus", device, "-b"], dest / "boot.log")
        time.sleep(20)
        for index, label in enumerate(order):
            log = run(["xcodebuild", "test-without-building", "-xctestrun", out / binaries[label]["manifest"],
                       "-destination", f"platform=iOS Simulator,id={device}", "-parallel-testing-enabled", "NO",
                       TEST], dest / f"{index}-{label}.log")
            if "TEST EXECUTE SUCCEEDED" not in log or "testSavedMatch]' passed" not in log:
                raise RuntimeError("Missing passing benchmark test")
            products = (out / binaries[label]["manifest"]).parent
            bundle = plistlib.loads((products / "Release-iphonesimulator/BaseballMaster.app/Info.plist").read_bytes())
            container = Path(checked(["xcrun", "simctl", "get_app_container", device,
                                      bundle["CFBundleIdentifier"], "data"]))
            sample = container / "Documents/BMScoreTiming.json"
            values = json.loads(sample.read_bytes())
            sample.unlink()  # Each subsequent run must produce its own samples.
            if ({name: len(xs) for name, xs in values.items()} != dict(pitch=60, undo=24, redo=24, load=24, replay=24)
                    or any(type(n) is not int or n <= 0 for xs in values.values() for n in xs)):
                raise RuntimeError("Incomplete benchmark")
            if "vnode unlinked while in use" in log:
                raise RuntimeError("Benchmark database was removed while still open")
            samples.append(dict(label=label, nanoseconds=values))
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], capture_output=True)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)
    metrics = {}
    for key in samples[0]["nanoseconds"]:
        metrics[key] = {label: stats([n for s in samples if s["label"] == label for n in s["nanoseconds"][key]])
                        for label in labels(binaries)}
    result = dict(model=MODELS[model], runtime="26.2", units="milliseconds", order=order,
                  metrics=metrics, raw=samples, inputs=binaries)
    (dest / "timings.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(metrics), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", default="d05ccb4")
    parser.add_argument("--kmp-pair", action="store_true",
                        help="Compare a committed KMP baseline with KMP HEAD using the same ScoringKit")
    parser.add_argument("--overlay", action="append", default=[], metavar="BaseballMaster/File.swift",
                        help="Build a KMP pair with this application file overlaid on the candidate. Repeat as needed.")
    parser.add_argument("--overlay-root", type=Path, default=ROOT,
                        help="Use an isolated copy of the application files for --overlay")
    parser.add_argument("--build-only", action="store_true")
    parser.add_argument("--compare-with", type=Path, help="Compare the original, prior KMP and current applications")
    parser.add_argument("--built", type=Path, help="Reuse a previously prepared timing directory")
    parser.add_argument("--candidate-first", action="store_true",
                        help="Counterbalance a previous ABBA measurement with BAAB")
    parser.add_argument("--model", choices=list(MODELS), action="append")
    args = parser.parse_args()
    if args.overlay and (args.compare_with or args.built):
        parser.error("--overlay prepares a new pair from --baseline")
    if args.kmp_pair and (args.compare_with or args.built or args.overlay):
        parser.error("--kmp-pair compares --baseline and HEAD without overlays or archived builds")
    if args.built:
        out = args.built.resolve(strict=True)
        binaries = json.loads((out / "inputs.json").read_text())
    else:
        reference = args.baseline if args.overlay else "HEAD"
        reference = checked(["git", "rev-parse", "--verify", "--end-of-options", reference + "^{commit}"])
        checked_sources = ["scripts/kmp/build-live-ios.sh", "shared/scoring-engine/build.gradle.kts",
                           "shared/scoring-engine/src/commonMain", "shared/scoring-engine/src/iosMain"]
        if args.kmp_pair:
            baseline = checked(["git", "rev-parse", "--verify", "--end-of-options", args.baseline + "^{commit}"])
            subprocess.run(["git", "diff", "--exit-code", baseline, reference, "--", *checked_sources],
                           check=True, cwd=ROOT)
        if not args.overlay:
            checked_sources.extend(["BaseballMaster", "BaseballMaster.xcodeproj"])
        subprocess.run(["git", "diff", "--exit-code", reference, "--", *checked_sources], check=True, cwd=ROOT)
        out = ROOT / "output/kmp-live" / ("timing-" + uuid4().hex[:8])
        out.mkdir(parents=True)
        binaries = {"probe": sha256(PROBE.read_bytes()).hexdigest(), "xcode": checked(["xcodebuild", "-version"])}
        revisions = [("after", reference)]
        if args.overlay or args.kmp_pair:
            binaries["kmp_pair"] = True
        if args.compare_with:
            import_pair(out, args.compare_with.resolve(strict=True), binaries)
        else:
            revisions.insert(0, ("before", args.baseline))
        for label, ref in revisions:
            commit = checked(["git", "rev-parse", "--verify", "--end-of-options", ref + "^{commit}"])
            binaries[label] = build(out, label, commit, live_expected=True if binaries.get("kmp_pair") else None,
                                    overlay=args.overlay if label == "after" else (),
                                    overlay_root=args.overlay_root.resolve())
        (out / "inputs.json").write_text(json.dumps(binaries, indent=2) + "\n")
    print(out, flush=True)
    validate_inputs(out, binaries)
    if not args.build_only:
        order = CANDIDATE_FIRST if args.candidate_first else ORDER
        if "legacy" in binaries:
            first = ("after", "legacy", "before") if args.candidate_first else ("before", "legacy", "after")
            order = first + tuple(reversed(first))
        for model in args.model or MODELS:
            measure(out, model, binaries, order)


if __name__ == "__main__":
    main()
