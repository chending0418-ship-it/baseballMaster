#!/usr/bin/env python3
"""Offline E/G validation using private Apple targets, temporary stores and synthetic exchange files."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import runpy
import shutil
import subprocess
from uuid import uuid4

DD = runpy.run_path(str(Path(__file__).with_name("kmp-apple-pitches.py")))
ROOT = DD["ROOT"]
OUT = ROOT / "output/kmp-g/apple"
HOST = OUT / "host"
DERIVED = OUT / "DerivedData"
PRODUCTS = DERIVED / "Build/Products"
MODELS = DD["MODELS"]
EXCHANGE = OUT.parent / "exchange"
ANDROID = ROOT.parent / "baseball-scorekeeper-android/output/kmp-g/exchange"
ARCHIVE = ROOT / "output/validation"
SUITES = ["AndroidBackupReturnTests", "AndroidGameReplayTests", "BackupIdentityTests", "BackupMergeTests",
          "BackupVersionTests", "EarnedRunReconstructionTests", "PlayRulingMigrationTests", "StartingLineupTests",
          "MatchLabExchangeTests"]
LOCAL_ONLY = """
testCustomUmpireRulingOverridesHitRBIEarnedRunAndErrorResponsibility
testCustomUmpireRulingCanCreditHitRBIAndEarnedRun
testTiebreakConfigurationAndPinchRunnerKeepAutomaticUnearnedStatusAcrossPitchingChange
testV11StableAppearanceBeforePitchAcrossUndoRedoAndRestart
testV11RunCapPreservesHomeRunAndCapsRunsRBIAndPitcherResponsibility
testPlayerPitchCountsPersistAcrossPitchingChangesUndoAndRestart
testV111PitcherPositionSwapIgnoresBenchAndReentryAccumulates
testV111LineupCancelInvalidStaleAndFailedSaveLeaveGameAndRostersUnchanged
testV111BothTeamsReorderAnchorsCurrentAppearanceAndNextBatter
testV111PinchRunnerAndFielderReentryKeepSlotsAndPitcherIdentity
testV111TwoWayPitcherCanKeepDHAndReturnToMoundUsingDraftOrQuickChange
testV111BothPitcherLimitsRemainVisibleAcrossThirdOutUndoAndReentry
testV111ExplicitLegacyPitcherAndStatisticsAreNotSilentlyMoved
testV111BatterReturningWithinSameAppearanceKeepsLastBatterAndRecordedPitchOwners
testV30StalePitcherConfirmationAndWrongTokenDoNotApply
testLiveProjectionUsesStableAppearanceIDsAndUndoRemovesEvents
testLiveRestartRetriesSameCreationIdentityAndCoalescesLatestSavedState
testLiveConflictBlocksPublishingAndRestoreDetachesWithoutChangingLocalGame
testV21LiveFailedSaveNeverPublishesAndRestartSendsLatestCorrection
testV30SharedDirectoryRetryAfterRelaunchUsesSameOperationAndBinding
testV30SharedDirectoryRequiresDurableInputBeforeSending
testV30SharedDirectoryAcknowledgmentDiskFailureRetainsRetryWithoutDuplicate
testV30SharedDirectoryRecoveryEpochBlocksOldPendingSubmission
""".split()
TEST_FILE = ROOT / "BaseballMasterTests/GameStoreTests.swift"
LOCAL_ONLY += re.findall(r"\bfunc (testHistory\w+)\(", TEST_FILE.read_text())
TESTS = ["-only-testing:BaseballMasterTests/" + name for name in SUITES]
TESTS += ["-only-testing:BaseballMasterTests/GameStoreTests/" + name for name in LOCAL_ONLY]
MODEL = ROOT / "BaseballMaster/Season/SeasonModels.swift"
RECOVERY = ROOT / "BaseballMaster/MatchLab/SeasonRecovery.swift"
TEST = ROOT / "BaseballMasterTests/MatchLabExchangeTests.swift"
RETURN = ROOT / "BaseballMasterTests/MatchLabReturnTests.swift"
ROUND_TRIPS = [
    "PlayRulingMigrationTests/testRoomReturnsOnlyUpdatedGameAcrossBothFormatsAndColdStart",
    "PlayRulingMigrationTests/testSecondAndroidReturnStillOnlyContinuesC02",
    "PlayRulingMigrationTests/testSplitEarnedRunReturnsKeepTheReviewedPitcherAndAllowContinuation",
    "PlayRulingMigrationTests/testSplitEarnedRunAfterCancelledHomerSurvivesBothFormats",
    "MatchLabReturnTests/testSwingReturnsBothFormatsWithoutLosingFirstCorrection",
]
RETURN_TESTS = ["-only-testing:BaseballMasterTests/" + case for case in ROUND_TRIPS]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def sources():
    files = [MODEL, RECOVERY, TEST, RETURN, TEST_FILE, Path(__file__).resolve()]
    files += [ROOT / f"BaseballMasterTests/{name}.swift" for name in SUITES]
    files += list((ROOT / "BaseballMaster").glob("*.swift"))
    return {str(path.relative_to(ROOT)): digest(path) for path in sorted(set(files))}


def run(name, args):
    logfile = OUT / f"{name}.log"
    print(name, logfile, flush=True)
    with logfile.open("w") as log:
        result = subprocess.run(["xcodebuild", "-jobs", "2", *args], cwd=HOST, stdout=log, stderr=subprocess.STDOUT)
    text = logfile.read_text(errors="replace")
    for line in text.splitlines():
        if any(word in line for word in ("error:", " skipped (", "BM_RECOVERY", "BM_WRITER", "Executed ", "** TEST")):
            print(line[:400], flush=True)
    if result.returncode:
        raise RuntimeError(text[-1200:])
    return text


def build():
    for folder in ("BaseballMaster.xcodeproj", "BaseballMaster", "BaseballMasterTests", "BaseballMasterUITests",
                   "contracts/fixtures/ios-320-android-090"):
        shutil.copytree(ROOT / folder, HOST / folder, dirs_exist_ok=True,
                        ignore=shutil.ignore_patterns("xcuserdata", "*.xcuserstate"))
    # Use the real C sidecar model, including its persistence and assignment safeguards.
    # The exchange host doesn't need the statistics library or any production entry point.
    model = MODEL.read_text()
    models = model[model.index("struct SeasonCup:"):model.index("struct SeasonPoint:")] + model[model.index("struct SeasonBook:"):]
    app = HOST / "BaseballMaster/BaseballMasterApp.swift"
    app.write_text("import SwiftUI\n@main struct BaseballMasterApp: App {\n"
                   "    var body: some Scene { WindowGroup { Color.clear } }\n}\n" + models + "\n" + RECOVERY.read_text())
    with (HOST / "BaseballMasterTests/GameStoreTests.swift").open("a") as stream:
        stream.write("\n" + TEST.read_text() + "\n" + RETURN.read_text())
    run("build", ["-project", str(HOST / "BaseballMaster.xcodeproj"), "-scheme", "BaseballMaster",
                  "-configuration", "Debug", "-derivedDataPath", str(DERIVED),
                  "-destination", "generic/platform=iOS Simulator", "ARCHS=arm64",
                  "COMPILER_INDEX_STORE_ENABLE=NO", *TESTS, *RETURN_TESTS, "build-for-testing"])
    (OUT / "inputs.json").write_text(json.dumps(sources(), indent=2) + "\n")


def app_documents(device):
    return Path(subprocess.check_output(["xcrun", "simctl", "get_app_container", device,
                                         "com.jasonchen.baseballmaster", "data"], text=True).strip()) / "Documents"


def inject(device, stage, archive, derived=DERIVED):
    if not DD["load_archived_examples"](device, derived, archive):
        raise FileNotFoundError("Build 38 archive needed for legacy round trips")
    documents = app_documents(device)
    files = {"Cross37/live-swing.bmandroid": ARCHIVE / "3.2.0/cross-build37/live-swing.bmandroid",
             "Cross37/android-cups.json": ANDROID / "android-cups.json",
             "Cross38/exchange/cases.json": ANDROID / "build38/cases.json",
             "Cross38/exchange/android-build38.bmandroid": ANDROID / "build38/android-build38.bmandroid",
             "Cross38/exchange/android-pro-95.bmandroid": ANDROID / "pro/android-pro-95.bmandroid"}
    for name in ("current.bmbackup", "whole.bmandroid", "nine-games.bmandroid"):
        files["Cross37/native/" + name] = ARCHIVE / "android/0.9.0/f09/native" / name
    for path in ("returns", "merge-fixtures"):
        for file in (ANDROID / path).rglob("*"):
            if file.suffix in (".bmbackup", ".bmandroid"):
                files["Cross37/" + str(file.relative_to(ANDROID))] = file
    for target, source in files.items():
        dest = documents / target
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, dest)
    evidence = {k: {"input": str(v), "sha256": digest(v)} for k, v in files.items()}
    (archive / "inputs.json").write_text(json.dumps(evidence, indent=2) + "\n")


def export(device, bundle, output):
    dest = bundle.parent / (bundle.stem + "-attachments")
    subprocess.run(["xcrun", "xcresulttool", "export", "attachments", "--path", str(bundle), "--output-path", str(dest)],
                   check=True, stdout=subprocess.DEVNULL)
    documents = app_documents(device)
    files = {name: documents / "Cross38" / name for name in ("ios-rulings.bmbackup", "apple-after-android.bmbackup")}
    for scenario in ("pending", "reviewed", "cancel-pending", "cancel-reviewed"):
        name = "ios-split-" + scenario + ".bmbackup"
        files[name] = documents / "Cross38" / name
    files["apple-cups.json"] = documents / "Cross37/apple-cups.json"
    for case in json.loads((dest / "manifest.json").read_text()):
        for item in case["attachments"]:
            match = re.match(r"(after-[a-z0-9-]+|swing-plus-ball)(?:_.*)?\.bmbackup$", item["suggestedHumanReadableName"])
            if match:
                files[match[1] + ".bmbackup"] = dest / item["exportedFileName"]
    if len(files) != 22:
        raise RuntimeError("Missing return(s): " + str(sorted(files)))
    output.mkdir(parents=True, exist_ok=True)
    for name, file in files.items():
        shutil.copyfile(file, output / name)
    (output / "checksums.json").write_text(json.dumps({name: digest(output / name) for name in sorted(files)}, indent=2) + "\n")


def inject_replies(device, stage, archive):
    """Only fresh outputs of this Apple device and the matching Android replay."""
    app = PRODUCTS / "Debug-iphonesimulator/BaseballMaster.app"
    subprocess.run(["xcrun", "simctl", "install", device, str(app)], check=True)
    target = app_documents(device) / "Cross38"
    source, reply = EXCHANGE / stage, ANDROID / stage
    files = {"source.bmbackup": source / "ios-rulings.bmbackup",
             "sent-to-room.bmbackup": source / "apple-after-android.bmbackup",
             "swing-plus-ball.bmbackup": source / "swing-plus-ball.bmbackup",
             "exchange/android-c02-resumed.bmandroid": reply / "android-c02-resumed.bmandroid"}
    for ext in (".bmbackup", ".bmandroid"):
        files["exchange/ios-rulings-return" + ext] = reply / ("ios-rulings-return" + ext)
        files["swing-replied" + ext] = reply / ("swing-replied" + ext)
        for scenario in ("pending", "reviewed", "cancel-pending", "cancel-reviewed"):
            stem = "ios-split-" + scenario
            files["split-er/" + stem + ".bmbackup"] = source / (stem + ".bmbackup")
            files["split-er/" + stem + "-return" + ext] = reply / (stem + "-return" + ext)
    sealed = json.loads((source / "checksums.json").read_text())
    for name, file in files.items():
        if file.parent == source and digest(file) != sealed[file.name]:
            raise RuntimeError("Apple source changed since export: " + file.name)
        (target / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(file, target / name)
    evidence = {k: {"input": str(v), "sha256": digest(v)} for k, v in files.items()}
    (archive / "inputs.json").write_text(json.dumps(evidence, indent=2) + "\n")


def run_simulator(stage, runtime, replies=False):
    name = stage + "-return" if replies else stage
    if json.loads((OUT / "inputs.json").read_text()) != sources():
        raise RuntimeError("Rebuild required")
    (xctestrun,) = PRODUCTS.glob("BaseballMaster_iphonesimulator*.xctestrun")
    unique = uuid4().hex[:10]
    bundle = OUT / (name + "-" + unique + ".xcresult")
    archive = OUT / (name + "-incoming")
    archive.mkdir(parents=True, exist_ok=True)
    device = subprocess.check_output(["xcrun", "simctl", "create", "BM-exchange-" + unique,
                                      "com.apple.CoreSimulator.SimDeviceType." + MODELS[stage],
                                      "com.apple.CoreSimulator.SimRuntime.iOS-" + runtime.replace(".", "-")], text=True).strip()
    try:
        subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True, stdout=subprocess.DEVNULL)
        if replies:
            inject_replies(device, stage, archive)
        else:
            inject(device, stage, archive)
        tests = RETURN_TESTS if replies else TESTS
        text = run(name, ["test-without-building", "-xctestrun", str(xctestrun), "-destination",
                           "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
                           "-resultBundlePath", str(bundle), *tests])
        if " skipped (" in text:
            raise RuntimeError("Skipped required tests")
        if replies:
            for case in ROUND_TRIPS:
                if case.replace("/", " ") + "]' passed" not in text:
                    raise RuntimeError("Missing return: " + case)
            return
        for name in SUITES:
            if "Test Suite '" + name + "' passed" not in text:
                raise RuntimeError("Missing: " + name)
        for test in LOCAL_ONLY:
            if f"GameStoreTests {test}]' passed" not in text:
                raise RuntimeError("Missing: " + test)
        export(device, bundle, EXCHANGE / stage)
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)
        print("Deleted dedicated simulator", device, flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("stage", nargs="?", choices=["all", "build", "phone", "pad"], default="all")
    cli.add_argument("--runtime", default="26.2")
    cli.add_argument("--reuse-build", action="store_true")
    cli.add_argument("--replies", action="store_true", help="Read back the fresh Android replies for this device.")
    args = cli.parse_args()
    if not args.reuse_build:
        build()
    for kind in MODELS:
        if args.stage in ("all", kind):
            run_simulator(kind, args.runtime, args.replies)
