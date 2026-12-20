#!/bin/bash
# Offline JVM tests only. All Room files belong to disposable Robolectric contexts.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
export BM_KMP_ROOT="$(cd "${BM_KMP_ROOT:-$root}" && pwd)"
out="$root/output/kmp-g"
mode="${1:-baseline}"
export BM_IOS_FIXTURES="$root/contracts/fixtures/ios-320-android-090"
export BM_G_OUTPUT="${BM_G_OUTPUT:-$out/exchange}"
mkdir -p "$out" "$BM_G_OUTPUT"
(cd "$BM_IOS_FIXTURES" && shasum -a 256 -c backup-sha256.txt) | tee "$out/fixtures.log"
gradle=(scripts/android/gradle.sh --offline --project-cache-dir "$root/output/kmp-season-play/android/project-cache"
    --no-daemon --max-workers=1 --console plain -PseasonPlay=enabled
    "-ProbolectricRepository=file://$root/output/cache/android/robolectric")
app=()
core=()
case "$mode" in
  baseline)
    export BM_F09_OUTPUT="$BM_G_OUTPUT/returns" BM_F09_MERGE_OUTPUT="$BM_G_OUTPUT/merge-fixtures"
    export BM_038_OUTPUT="$BM_G_OUTPUT/build38" BM_HANDOFF_RESULTS="$BM_G_OUTPUT/handoff"
    mkdir -p "$BM_038_OUTPUT" "$BM_HANDOFF_RESULTS"
    unset BM_G_APPLE BM_G_DEVICE BM_038_IOS
    app=('Build38ExchangeTest.native*' DeviceMergeTest 'F09*Test' AppleImportTransactionTest DeviceBackupJsonSafetyTest
        SharedRosterLocalGameTest ScheduledPlanningStorageTest TeamArchiveRecoveryTest TeamArchiveStoreTest
        ScheduleWriterTrialTest)
    core=(SeasonRelationsTest NativeTrialReplayTest HistorySafetyTest HistorySubstitutionParityTest
        RunnerErrorResponsibilityTest ScheduleCheckpointTest TeamScheduleTest TeamBroadcastTest LiveProjectionTest
        AppleGameContinuationTest AppleHistoryCommandCodecTest AppleSourceBackupTest AppleStateProjectionTest
        AppleArchiveHistoryTest AppleReplayPrototypeTest AppleStoredGameValidationTest AppleRosterBackupTest
        AppleNonemptyCheckpointTest AppleHandoffTest AppleTeamArchiveIntegrityTest AppleBackupEnvelopeTest
        AppleExportPrototypeTest AppleWireJsonTest AppleTerminalPitchTest)
    ;;
  phone|pad)
    export BM_G_APPLE="${BM_G_APPLE:-$BM_KMP_ROOT/output/kmp-g/exchange}" BM_G_DEVICE="$mode"
    export BM_038_IOS="$BM_G_APPLE/$mode" BM_038_OUTPUT="$BM_G_OUTPUT/$mode"
    export BM_SWING_PACKET="${BM_SWING_PACKET:-$BM_KMP_ROOT/output/validation/3.2.0/cross-build37/live-swing.bmandroid}"
    export BM_CALLED_PACKET="${BM_CALLED_PACKET:-$root/output/validation/android/0.9.0/f09/native/whole.bmandroid}"
    mkdir -p "$BM_038_OUTPUT"
    printf '1609c963a6800fb8f647e69a73815c40aa90e8fbc0d346954bb15d8a36e2956a  %s\n' "$BM_SWING_PACKET" | shasum -a 256 -c -
    printf 'b9af86477925394873e4bd23f3e2ebad890726fc6e918b17877785e7c18da859  %s\n' "$BM_CALLED_PACKET" | shasum -a 256 -c -
    shasum -a 256 "$BM_038_IOS"/{swing-plus-ball,apple-after-android,ios-rulings,ios-split-{,cancel-}{pending,reviewed}}.bmbackup \
        "$BM_038_IOS/apple-cups.json" > "$out/$mode-apple-inputs.txt"
    app=(Build38ExchangeTest.nativeGameMatrixSurvivesUndoReopenAndDeviceBackup 'Build38ExchangeTest.iPhone*' ReturnSwingTest)
    core=(Build38AppleReturnTest SeasonRelationsTest)
    ;;
  after)
    export BM_G_APPLE="${BM_G_APPLE:-$BM_KMP_ROOT/output/kmp-g/exchange}"
    export BM_CALLED_PACKET="${BM_CALLED_PACKET:-$root/output/validation/android/0.9.0/f09/native/whole.bmandroid}"
    unset BM_G_DEVICE
    shasum -a 256 "$BM_G_APPLE"/{phone,pad}/after-*.bmbackup "$BM_G_APPLE"/{phone,pad}/apple-cups.json \
        "$BM_CALLED_PACKET" "$BM_G_OUTPUT"/returns/*/whole.bmandroid > "$out/$mode-apple-inputs.txt"
    app=(ReturnedSelectionTest)
    core=(SeasonRelationsTest)
    ;;
  *) echo "Usage: $0 [baseline|phone|pad|after]" >&2; exit 2 ;;
esac

sources() {
    shasum -a 256 "$BM_KMP_ROOT/output/kmp-season-play/libs/scoring-engine-jvm.jar" \
        "$BM_KMP_ROOT/contracts/season-play/series.json" "$BM_KMP_ROOT/contracts/statistics-c/season.json" \
        android/{,app/,core/}build.gradle.kts scripts/android/{verify-exchange,gradle}.sh
    find android/{app,core}/src/{main,test,seasonPlayTest} android/core/src/statisticsC -name '*.kt' -print0 |
        xargs -0 shasum -a 256 | LC_ALL=C sort
}
sources > "$out/$mode-inputs.txt"
gradle+=(:app:testDebugUnitTest --rerun)
for test in "${app[@]}"; do gradle+=(--tests "cc.baseballmaster.scorekeeper.$test"); done
gradle+=(:core:test --rerun)
for test in "${core[@]}"; do gradle+=(--tests "cc.baseballmaster.core.$test"); done
"${gradle[@]}" --continue 2>&1 | tee "$out/$mode.log"
build="$root/output/kmp-season-play/android/build"
reports="$out/$mode-tests"
mkdir -p "$reports"
cp "$build"/app/test-results/testDebugUnitTest/*.xml "$build"/core/test-results/test/*.xml "$reports/"
sources > "$out/$mode-end-inputs.txt"
cmp "$out/$mode-inputs.txt" "$out/$mode-end-inputs.txt"
if [[ "$mode" != baseline ]]; then
    shasum -a 256 -c "$out/$mode-apple-inputs.txt"
fi
if [[ "$mode" == phone || "$mode" == pad ]]; then
    shasum -a 256 "$BM_038_OUTPUT"/*.{bmbackup,bmandroid} > "$out/$mode-returns.txt"
fi
python3 - "$reports" <<'PY' | tee "$out/$mode-summary.txt"
import pathlib, sys, xml.etree.ElementTree as ET

results = [ET.parse(p).getroot() for p in sorted(pathlib.Path(sys.argv[1]).glob("TEST-*.xml"))]
assert results
for suite in results:
    assert all(int(suite.get(key)) == 0 for key in ("errors", "failures", "skipped")), suite.attrib
    print(suite.get("name"), suite.get("tests"))
print("Verified",sum(int(suite.get("tests")) for suite in results),"tests in",len(results),"suites")
PY
