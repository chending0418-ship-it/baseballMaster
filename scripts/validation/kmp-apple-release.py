#!/usr/bin/env python3
"""Build the standard unsigned iPhoneOS Release and check its bundled scoring engines.

    python3 scripts/validation/kmp-apple-release.py

Does not install, sign, archive or upload anything. A new run preserves prior logs.
"""
import hashlib
import json
from pathlib import Path
import plistlib
import re
import subprocess
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/validation/3.3.0/statistics-live"
DERIVED = OUT / "DerivedDataDevice"
REQUIRED = ("ScoringKitLiveScoring", "ScoringKitSeasonEngine", "ScoringKitPreparedSeason")
FORBIDDEN = ("ScoringKitScoringProbe", "SeasonCFixture", "BM_SEASON_FIXTURE", "BM_SEASON_BENCH",
             "--season-c-preview", "--live-production-persistent-test", "BM_KMP_LIVE")


def read(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True).strip()


def inspect(app):
    info = plistlib.loads((app / "Info.plist").read_bytes())
    path = app / info["CFBundleExecutable"]
    binary = path.read_bytes()
    missing = [key for key in REQUIRED if key.encode() not in binary]
    unexpected = [key for key in FORBIDDEN if key.encode() in binary]
    if missing or unexpected:
        raise RuntimeError(f"Missing APIs {missing} or unexpected test markers {unexpected}")
    arch = read("xcrun", "lipo", "-archs", path)
    platform = read("xcrun", "vtool", "-show-build", path)
    if (arch != "arm64" or not re.search(r"\bplatform\s+IOS\b", platform)
            or info["CFBundleSupportedPlatforms"] != ["iPhoneOS"]):
        raise RuntimeError(f"Expected an arm64 iOS device executable, found {arch}\n{platform}")
    if "LC_CODE_SIGNATURE" in read("xcrun", "otool", "-l", path):
        raise RuntimeError("Expected an unsigned executable")
    disallowed = {"ScoringKit.framework", "pilot.json", "season.json", "legacy.json", "_CodeSignature",
                  "embedded.mobileprovision", "BaseballMaster.debug.dylib"}
    extra = [str(item.relative_to(app)) for item in app.rglob("*")
             if item.name in disallowed or item.suffix == ".xctest"]
    if extra or "ScoringKit.framework/" in read("xcrun", "otool", "-L", path):
        raise RuntimeError(f"Unexpected embedded artifacts or dynamic ScoringKit linkage: {extra}")
    return {"bundle": info["CFBundleIdentifier"], "version": info["CFBundleShortVersionString"],
            "build": info["CFBundleVersion"], "architecture": arch, "platform": "iPhoneOS",
            "sha256": hashlib.sha256(binary).hexdigest(), "staticAPIs": REQUIRED,
            "unsigned": True, "excludedTestMarkers": FORBIDDEN, "excludedArtifacts": sorted(disallowed)}


def main():
    run = OUT / "releases" / uuid4().hex[:10]
    run.mkdir(parents=True)
    log = run / "build.log"
    print(log, flush=True)
    commit = read("git", "rev-parse", "HEAD")
    with log.open("w") as stream:
        subprocess.run(["xcodebuild", "-project", "BaseballMaster.xcodeproj", "-scheme", "BaseballMaster",
                        "-configuration", "Release", "-destination", "generic/platform=iOS", "-jobs", "1",
                        "-derivedDataPath", DERIVED, "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO",
                        "COMPILER_INDEX_STORE_ENABLE=NO", "build"],
                       cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT, check=True)
    app = DERIVED / "Build/Products/Release-iphoneos/BaseballMaster.app"
    result = {"sourceHeadAtStart": commit, "app": str(app.relative_to(ROOT)), **inspect(app)}
    (run / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
