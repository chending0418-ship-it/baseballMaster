#!/usr/bin/env python3
"""Build the isolated D scoring desk and run its synthetic examples on disposable Apple simulators.

First assemble the D ScoringKit framework. Only the generated Xcode copy under
output/kmp-d/apple has this entry point. It uses no GameStore or network services.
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
OUT = ROOT / "output/kmp-d/apple"
SCREENS = OUT.parent / "screens"
HOST = OUT / "host"
DERIVED = OUT / "DerivedData"
KIT = OUT.parent / "XCFrameworks/release/ScoringKit.xcframework/ios-arm64-simulator"
MODELS = {"phone": "iPhone-17-Pro", "pad": "iPad-Pro-11-inch-M5-12GB"}
TESTS = ["-only-testing:BaseballMasterTests/PitchLabNativeTests", "-only-testing:BaseballMasterUITests/PitchLabScreens"]
REGRESSIONS = ["PitchRulingTests", "BattingRulingTests", "PlayActionTests", "PlayRulingMigrationTests"]
PHONE_TESTS = ["-only-testing:BaseballMasterTests/" + name for name in REGRESSIONS]
SHOTS = {"ready", "decision", "wild", "review", "corrected", "next", "timing", "walkoff", "final", "reopened"}
SAMPLES = ROOT / "contracts/pitches-d/cases.json"


def append(path, *sections):
    with (HOST / path).open("a") as stream:
        stream.write("\n" + "\n".join(sections) + "\n")


def inject(path, original, replacement):
    source = HOST / path
    text = source.read_text()
    if text.count(original) != 1:
        raise ValueError(f"Expected exactly one insertion point in {source} for {original}")
    source.write_text(text.replace(original, replacement))


def sources():
    return sorted((ROOT / "BaseballMaster/PitchLab").glob("*.swift"))


def fingerprints():
    files = sources() + [KIT / "ScoringKit.framework/ScoringKit", SAMPLES, ROOT / "BaseballMaster/DesignSystem.swift",
                         ROOT / "BaseballMaster/Components.swift", ROOT / "BaseballMasterTests/PitchLabNativeTests.swift",
                         ROOT / "BaseballMasterUITests/PitchLabScreens.swift", Path(__file__).resolve()]
    files.extend(ROOT / "BaseballMasterTests" / (name + ".swift") for name in REGRESSIONS)
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in files}


def prepare(release=False):
    identities = fingerprints()
    for folder in ("BaseballMaster.xcodeproj", "BaseballMaster", "BaseballMasterTests", "BaseballMasterUITests",
                   "contracts/fixtures/ios-320-android-090"):
        shutil.copytree(ROOT / folder, HOST / folder, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns("xcuserdata", "*.xcuserstate"))
    # Use the existing build targets and dependencies. Replace the entry point in
    # this disposable host so that unit tests also bypass all production startup.
    app = "BaseballMaster/BaseballMasterApp.swift"
    (HOST / app).write_text("import SwiftUI\n@main struct BaseballMasterApp: App {\n"
                            "    var body: some Scene { WindowGroup { PitchLabRoot() } }\n}\n")
    append(app, *(path.read_text() for path in sources()))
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
    if not release:
        sample = base64.b64encode(SAMPLES.read_bytes()).decode()
        append("BaseballMasterTests/PitchRulingTests.swift", 'private let pitchLabExamples = Data(base64Encoded: "' + sample + '")!',
               (ROOT / "BaseballMasterTests/PitchLabNativeTests.swift").read_text())
        append("BaseballMasterUITests/BaseballMasterUITests.swift", (ROOT / "BaseballMasterUITests/PitchLabScreens.swift").read_text())
    name = "release-inputs.json" if release else "inputs.json"
    (OUT / name).write_text(json.dumps(identities, indent=2) + "\n")


def run(stage, args):
    path = OUT / (stage + ".log")
    print(stage, path, flush=True)
    with path.open("w") as stream:
        process = subprocess.run(["xcodebuild", "-jobs", "2", *args], cwd=HOST, stdout=stream, stderr=subprocess.STDOUT)
    text = path.read_text(errors="replace")
    for line in text.splitlines():
        if any(item in line for item in ("BM_PITCH ", "error:", "Executed ", "** TEST", "** BUILD")):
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
    if b"ScoringKitPitchEngine" not in binary or b"BM_PITCH " in binary:
        raise RuntimeError("Unexpected engine or test linkage in unsigned validation app")
    print("Unsigned isolated validation build", app)


def build():
    prepare()
    run("build", ["-project", str(HOST / "BaseballMaster.xcodeproj"), "-scheme", "BaseballMaster",
                  "-configuration", "Debug", "-derivedDataPath", str(DERIVED),
                  "-destination", "generic/platform=iOS Simulator", "ARCHS=arm64",
                  "COMPILER_INDEX_STORE_ENABLE=NO", 'FRAMEWORK_SEARCH_PATHS=$(inherited) "' + str(KIT) + '"',
                  *TESTS, *PHONE_TESTS, "build-for-testing"])


def export(stage, bundle):
    dest = bundle.parent / (bundle.stem + "-attachments")
    subprocess.run(["xcrun", "xcresulttool", "export", "attachments", "--path", str(bundle), "--output-path", str(dest)],
                   check=True, stdout=subprocess.DEVNULL)
    found = {}
    for case in json.loads((dest / "manifest.json").read_text()):
        for item in case["attachments"]:
            match = re.search(r"pitch-([a-z][a-z0-9-]*)", item["suggestedHumanReadableName"])
            if match:
                found[match[1]] = dest / item["exportedFileName"]
    if not SHOTS.issubset(found):
        raise RuntimeError(f"Missing screenshot(s) {SHOTS.difference(found)}")
    SCREENS.mkdir(parents=True, exist_ok=True)
    for key, path in found.items():
        if not path.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"):
            raise RuntimeError("Invalid native screenshot: " + str(path))
        shutil.copyfile(path, SCREENS / f"{stage}-{key}.png")


def load_archived_examples(device, derived=DERIVED, out=OUT):
    # Additional synthetic Room exchange inputs from the Build 38 validation
    # archive. Dependent migration tests skip explicitly if the archive is absent.
    root = ROOT / "output/validation/android/0.9.0/build38"
    if not root.is_dir():
        print("No external Build 38 examples. The nine Cross38 tests will skip.", flush=True)
        return False
    app = derived / "Build/Products/Debug-iphonesimulator/BaseballMaster.app"
    subprocess.run(["xcrun", "simctl", "install", device, str(app)], check=True)
    container = subprocess.check_output(["xcrun", "simctl", "get_app_container", device,
                                         "com.jasonchen.baseballmaster", "data"], text=True).strip()
    target = Path(container) / "Documents/Cross38"
    paths = {"ios/ios-rulings.bmbackup": "source.bmbackup", "ios/apple-after-android.bmbackup": "sent-to-room.bmbackup",
             "pro/android-pro-95.bmandroid": "exchange/android-pro-95.bmandroid"}
    for name in ("cases.json", "android-build38.bmandroid", "ios-rulings-return.bmbackup", "ios-rulings-return.bmandroid",
                 "ios-c02-reviewed.bmbackup", "ios-c08-c13-revised.bmbackup", "ios-c02-forced.bmbackup", "android-c02-resumed.bmandroid"):
        paths["exchange/" + name] = "exchange/" + name
    for scenario in ("pending", "reviewed", "cancel-pending", "cancel-reviewed"):
        stem = "ios-split-" + scenario
        paths["ios/" + stem + ".bmbackup"] = "split-er/" + stem + ".bmbackup"
        for ext in (".bmbackup", ".bmandroid"):
            name = "split-er/" + stem + "-return" + ext
            paths[name] = name
    paths["split-er/android-cancel-reviewed.bmandroid"] = "split-er/android-cancel-reviewed.bmandroid"
    identities = {}
    for name, destination in paths.items():
        source = root / name
        data = source.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        manifest = (source.parent / "SHA256SUMS.txt").read_text()
        if f"{digest}  {source.name}" not in manifest.splitlines():
            raise RuntimeError("Archive checksum mismatch: " + name)
        identities[name] = digest
        (target / destination).parent.mkdir(parents=True, exist_ok=True)
        (target / destination).write_bytes(data)
    (out / "phone-cross38-inputs.json").write_text(json.dumps(identities, indent=2) + "\n")
    return True


def simulate(stage, runtime):
    if json.loads((OUT / "inputs.json").read_text()) != fingerprints():
        raise RuntimeError("Inputs changed since build. Run again without --reuse-build.")
    (xctestrun,) = (DERIVED / "Build/Products").glob("BaseballMaster_iphonesimulator*.xctestrun")
    unique = uuid4().hex[:10]
    bundle = OUT / (stage + "-" + unique + ".xcresult")
    device = subprocess.check_output(["xcrun", "simctl", "create", "BM-pitches-" + unique,
                                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[stage],
                                      "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")], text=True).strip()
    try:
        subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True, stdout=subprocess.DEVNULL)
        subprocess.run(["xcrun", "simctl", "status_bar", device, "override", "--time", "9:41",
                        "--batteryState", "charged", "--batteryLevel", "100"], check=True)
        archived = stage == "phone" and load_archived_examples(device)
        text = run(stage, ["test-without-building", "-xctestrun", str(xctestrun), "-destination",
                           "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
                           "-resultBundlePath", str(bundle), *TESTS, *(PHONE_TESTS if stage == "phone" else [])])
        if "** TEST EXECUTE SUCCEEDED **" not in text:
            raise RuntimeError("Incomplete native pitching verification")
        if stage == "phone":
            if archived and " skipped (" in text:
                raise RuntimeError("Unexpected skipped regression test with the external inputs installed")
            for name in REGRESSIONS:
                if f"Test Suite '{name}' passed" not in text:
                    raise RuntimeError("Missing Swift regression results for " + name)
        cases = {case["name"]: case["expected"] for case in json.loads(SAMPLES.read_text())}
        actual = re.findall(r"BM_PITCH (\S+) (\{[^\n]*\})", text)
        if len(actual) != len(cases) or {key: json.loads(row) for key, row in actual} != cases:
            raise RuntimeError("Native values differ from the reference cases")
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
