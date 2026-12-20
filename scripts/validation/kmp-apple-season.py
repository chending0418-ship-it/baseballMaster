#!/usr/bin/env python3
"""On-demand iOS C build with the native statistics screen, synthetic data and ephemeral simulators.

Build the framework with scripts/kmp/build.sh stats before running this file. The
default run builds once and exercises both simulators sequentially. The generated
host in output/kmp-c/apple/host is also usable without the preview launch flag.
"""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/kmp-c/apple"
SCREENS = OUT.parent / "screens"
HOST = OUT / "host"
DERIVED = OUT / "DerivedData"
KIT = OUT.parent / "XCFrameworks/release/ScoringKit.xcframework/ios-arm64-simulator"
MODELS = {"phone": "iPhone-17-Pro", "pad": "iPad-Pro-11-inch-M5-12GB"}
TESTS = ["-only-testing:BaseballMasterTests/SeasonCNativeTests", "-only-testing:BaseballMasterUITests/SeasonCScreens"]
SHOTS = {"cup", "player", "filter", "missing", "tournament", "empty"}


def embed(variable, source):
    data = base64.b64encode((ROOT / source).read_bytes()).decode()
    return 'let ' + variable + ' = Data(base64Encoded: "' + data + '")!'


def append(path, *sections):
    with (HOST / path).open("a") as stream:
        stream.write("\n" + "\n".join(sections) + "\n")


def inject(path, original, replacement):
    source = HOST / path
    text = source.read_text()
    if text.count(original) != 1:
        raise ValueError(f"Expected exactly one insertion point in {source} for {original}")
    source.write_text(text.replace(original, replacement))


def prepare(release=False):
    binary = KIT / "ScoringKit.framework/ScoringKit"
    if not binary.is_file():
        raise FileNotFoundError("Build the release ScoringKit using scripts/kmp/build.sh stats first")
    for folder in ("BaseballMaster.xcodeproj", "BaseballMaster", "BaseballMasterTests", "BaseballMasterUITests",
                   "contracts/fixtures/ios-320-android-090"):
        shutil.copytree(ROOT / folder, HOST / folder, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns("xcuserdata", "*.xcuserstate"))
    # The existing project has explicit file references. Compile the new sources
    # through those references in a disposable copy, with no shipping target edits.
    sources = sorted((ROOT / "BaseballMaster/Season").glob("*.swift"))
    append("BaseballMaster/StatisticsViews.swift", *(source.read_text() for source in sources))
    app = "BaseballMaster/BaseballMasterApp.swift"
    main = "BaseballMaster/MainViews.swift"
    inject(main, "NavigationStack { StatsOverviewView() }", "NavigationStack { SeasonHub() }")
    inject(main, 'SectionHeader(title: "最近比赛", subtitle: "按比赛日期排序")', """
                HStack {
                    SectionHeader(title: "最近比赛", subtitle: "按比赛日期排序")
                    SeasonAllGamesLink()
                }""")
    # Radius trial for this disposable host only. Keep system controls, circles
    # and all original button frames and hit targets intact.
    design = "BaseballMaster/DesignSystem.swift"
    inject(design, "static let cardRadius: CGFloat = 18", "static let cardRadius: CGFloat = 12")
    inject(design, "static let smallRadius: CGFloat = 12", "static let smallRadius: CGFloat = 8")
    inject(design, ".clipShape(RoundedRectangle(cornerRadius: 15, style: .continuous))",
           ".clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))")
    for decoration in (".clipShape(", "                "):
        inject(design, decoration + "RoundedRectangle(cornerRadius: 14, style: .continuous)",
               decoration + "RoundedRectangle(cornerRadius: 10, style: .continuous)")
    if release:
        return
    inject(app, "initialStore.runUpgradeReleaseAuditIfRequested()", """
        if AppLaunchArguments.values.contains("--season-c-preview") {
            try! SeasonCFixture.load(initialStore)
        }
        initialStore.runUpgradeReleaseAuditIfRequested()""")
    inject(app, ".task { store.liveBroadcasts.setForeground(true);", """
                .task { guard !AppLaunchArguments.values.contains("--season-c-preview") else { return }
                    store.liveBroadcasts.setForeground(true);""")
    inject(app, "if phase == .background { launchScreen.dismiss() }", """
                    guard !AppLaunchArguments.values.contains("--season-c-preview") else { return }
                    if phase == .background { launchScreen.dismiss() }""")
    append(app, "#if DEBUG", embed("seasonCData", "contracts/statistics-c/season.json"), "#endif",
           (ROOT / "BaseballMasterTests/SeasonCFixture.swift").read_text())
    append("BaseballMasterTests/PitchRulingTests.swift",
           embed("seasonCPilot", "contracts/scoring-ab/pilot.json"),
           embed("seasonCLegacy", "contracts/statistics-c/legacy.json"),
           (ROOT / "BaseballMasterTests/SeasonCNativeTests.swift").read_text())
    append("BaseballMasterUITests/BaseballMasterUITests.swift",
           (ROOT / "BaseballMasterUITests/SeasonCScreens.swift").read_text())
    inputs = sources + [binary, ROOT / design, ROOT / "contracts/statistics-c/season.json", ROOT / "contracts/statistics-c/legacy.json",
                        ROOT / "BaseballMasterTests/SeasonCFixture.swift", ROOT / "BaseballMasterTests/SeasonCNativeTests.swift",
                        ROOT / "BaseballMasterUITests/SeasonCScreens.swift", Path(__file__).resolve()]
    fingerprints = {str(file.relative_to(ROOT)): hashlib.sha256(file.read_bytes()).hexdigest() for file in inputs}
    (OUT / "inputs.json").write_text(json.dumps(fingerprints, indent=2) + "\n")


def run(stage, args):
    path = OUT / (stage + ".log")
    print(stage, path, flush=True)
    with path.open("w") as stream:
        process = subprocess.run(["xcodebuild", "-jobs", "2", *args], cwd=HOST, stdout=stream, stderr=subprocess.STDOUT)
    text = path.read_text(errors="replace")
    for line in text.splitlines():
        if any(item in line for item in ("BM_SEASON ", "error:", "Executed ", "** TEST", "** BUILD")):
            print(line[:1200])
    if process.returncode:
        raise RuntimeError(text[-1600:])
    return text


def release_build():
    global HOST, KIT
    HOST = OUT / "host-release"
    KIT = KIT.parent / "ios-arm64"
    prepare(release=True)
    run("release", ["-project", str(HOST / "BaseballMaster.xcodeproj"), "-scheme", "BaseballMaster",
                    "-configuration", "Release", "-derivedDataPath", str(OUT / "DerivedRelease"),
                    "-destination", "generic/platform=iOS", "CODE_SIGNING_ALLOWED=NO",
                    "COMPILER_INDEX_STORE_ENABLE=NO", 'FRAMEWORK_SEARCH_PATHS=$(inherited) "' + str(KIT) + '"', "build"])
    app = OUT / "DerivedRelease/Build/Products/Release-iphoneos/BaseballMaster.app"
    binary = (app / "BaseballMaster").read_bytes()
    if b"ScoringKitSeasonEngine" not in binary or any(marker in binary for marker in
            (b"SeasonCFixture", b"--season-c-preview", b"BM_SEASON ", b"seasonCData")):
        raise RuntimeError("Unexpected seasonal engine or preview symbols in device binary")
    print("Unsigned Release", app)


def build():
    prepare()
    run("build", ["-project", str(HOST / "BaseballMaster.xcodeproj"), "-scheme", "BaseballMaster",
                  "-configuration", "Debug", "-derivedDataPath", str(DERIVED),
                  "-destination", "generic/platform=iOS Simulator", "ARCHS=arm64",
                  "COMPILER_INDEX_STORE_ENABLE=NO", 'FRAMEWORK_SEARCH_PATHS=$(inherited) "' + str(KIT) + '"',
                  *TESTS, "build-for-testing"])


def export(stage, bundle):
    dest = bundle.parent / (bundle.stem + "-attachments")
    subprocess.run(["xcrun", "xcresulttool", "export", "attachments", "--path", str(bundle), "--output-path", str(dest)],
                   check=True, stdout=subprocess.DEVNULL)
    found = {}
    for case in json.loads((dest / "manifest.json").read_text()):
        for item in case["attachments"]:
            match = re.search(r"season-([a-z]+)", item["suggestedHumanReadableName"])
            if match:
                found[match[1]] = dest / item["exportedFileName"]
    if not SHOTS.issubset(found):
        raise RuntimeError(f"Missing screenshot(s) {SHOTS.difference(found)}")
    SCREENS.mkdir(parents=True, exist_ok=True)
    for key, path in found.items():
        shutil.copyfile(path, SCREENS / f"{stage}-{key}.png")


def simulate(stage, runtime):
    (xctestrun,) = (DERIVED / "Build/Products").glob("BaseballMaster_iphonesimulator*.xctestrun")
    unique = uuid4().hex[:10]
    bundle = OUT / (stage + "-" + unique + ".xcresult")
    device = subprocess.check_output(["xcrun", "simctl", "create", "BM-season-" + unique,
                                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[stage],
                                      "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")], text=True).strip()
    try:
        subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True, stdout=subprocess.DEVNULL)
        subprocess.run(["xcrun", "simctl", "status_bar", device, "override", "--time", "9:41",
                        "--batteryState", "charged", "--batteryLevel", "100"], check=True)
        text = run(stage, ["test-without-building", "-xctestrun", str(xctestrun), "-destination",
                           "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
                           "-resultBundlePath", str(bundle), *TESTS])
        for key in ("allB", "cupB", "dayCupB", "cupA", "cupC", "cup", "legacy"):
            if "BM_SEASON " + key + " " not in text:
                raise RuntimeError("Missing native verification for " + key)
        export(stage, bundle)
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)
        print("Deleted dedicated simulator", device, flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("stage", nargs="?", choices=["all", "build", "phone", "pad", "release"], default="all")
    cli.add_argument("--runtime", default="26.2")
    cli.add_argument("--reuse-build", action="store_true", help="Use a prior build from this script without recompiling.")
    args = cli.parse_args()
    if args.stage == "release":
        release_build()
        raise SystemExit(0)
    if not args.reuse_build:
        build()
    for key in MODELS:
        if args.stage in (key, "all"):
            simulate(key, args.runtime)
