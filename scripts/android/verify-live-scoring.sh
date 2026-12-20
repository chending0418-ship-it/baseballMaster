#!/bin/bash
# Exercise the default app on a dedicated, disposable API 31 AVD.
# Test-only fixtures and ART tracing run outside the app source set.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
out="$root/output/validation/1.0.0/kmp-live"
build="$root/output/cache/android/build"
apk="$build/app/outputs/apk"
mkdir -p "$out"
gradle=(scripts/android/gradle.sh --console plain --max-workers=1)
emulator=false
exchange=false
before_kmp=false
for arg in "$@"; do
    case "$arg" in
        --offline) gradle+=(--offline) ;;
        --emulator) emulator=true ;;
        --exchange) exchange=true ;;
        --before-kmp) before_kmp=true ;;
        *) echo "Usage: $0 [--offline] [--emulator] [--exchange] [--before-kmp]" >&2; exit 2 ;;
    esac
done
if "$before_kmp" && [[ "$emulator" != true || -z "${BM_BASELINE_APK:-}" ]]; then
    echo 'Use --before-kmp with --emulator and BM_BASELINE_APK.' >&2
    exit 2
fi
tasks=(:core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest)
if "$exchange"; then
    # Optional historical exchanges are synthetic. Keep the original archives
    # read-only, including the Build 37 files looked up relative to BM_038_OUTPUT.
    legacy="$root/output/validation/android/0.9.0"
    export BM_IOS_FIXTURES="$root/contracts/fixtures/ios-320-android-090"
    export BM_038_IOS="$legacy/build38/ios"
    export BM_038_OUTPUT="$out/roundtrip/android"
    export BM_HANDOFF_RESULTS="$out/roundtrip/handoff"
    export BM_F09_OUTPUT="$out/roundtrip/returns"
    export BM_F09_MERGE_OUTPUT="$out/roundtrip/merge"
    mkdir -p "$BM_038_OUTPUT" "$BM_HANDOFF_RESULTS" "$BM_F09_OUTPUT" "$BM_F09_MERGE_OUTPUT"
    (cd "$BM_IOS_FIXTURES" && shasum -a 256 -c backup-sha256.txt) | tee "$out/fixture-inputs.log"
    shasum -a 256 "$BM_038_IOS"/*.bmbackup >> "$out/fixture-inputs.log"
    for file in "$legacy"/f09/returns/*/whole.bmandroid; do
        folder="$out/f09/returns/$(basename "$(dirname "$file")")"
        mkdir -p "$folder"
        cp "$file" "$folder/whole.bmandroid"
        cmp "$file" "$folder/whole.bmandroid"
        shasum -a 256 "$folder/whole.bmandroid" >> "$out/fixture-inputs.log"
    done
    tasks+=(:core:teamServiceTest :core:liveServiceTest)
fi
"${gradle[@]}" "${tasks[@]}" 2>&1 | tee "$out/build.log"
python3 - "$build" "$exchange" <<'PY' | tee "$out/checks.txt"
from hashlib import sha256
from pathlib import Path
import re
import sys
from xml.etree import ElementTree
from zipfile import ZipFile
build = Path(sys.argv[1])
tests = [('core', 'test'), ('app', 'testDebugUnitTest')]
if sys.argv[2] == 'true':
    tests += [('core', 'teamServiceTest'), ('core', 'liveServiceTest')]
for target, task in tests:
    suites = [ElementTree.parse(f).getroot() for f in (build / target / 'test-results' / task).glob('TEST-*.xml')]
    counts = {k: sum(int(s.get(k, '0')) for s in suites) for k in ['tests', 'errors', 'failures', 'skipped']}
    assert counts['tests'] > counts['skipped'] and counts['errors'] == counts['failures'] == 0, counts
    if sys.argv[2] == 'true':
        assert not counts['skipped'], (target, task, counts)
    print(target, task, counts)
sources = Path("shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules")
for name in ['LiveScoring', 'MatchEngine', 'LineupReplay', 'BattingDecision', 'HalfInningRuns', 'PitchDecision', 'PitcherInningUsage', 'RunAdjudication']:
    source = (sources / (name + '.kt')).read_text()
    compiled = (build / 'core/generated/liveScoring' / (name + '.kt')).read_text()
    expected = source if name == 'LiveScoring' else source.replace(
        'package cc.baseballmaster.scoring.rules',
        'package cc.baseballmaster.scoring.live\n\nimport cc.baseballmaster.core.*\nimport cc.baseballmaster.scoring.rules.*', 1)
    assert compiled == expected, name
    print(name, sha256(source.encode()).hexdigest())
statistics = build / 'core/generated/liveStatistics'
common = sources.parent
jvm = Path("shared/scoring-engine/src/jvmMain/kotlin/cc/baseballmaster/scoring")
files = [*sorted(common.glob('Season*.kt')), common / 'ScoringInput.kt', jvm / 'VenueCalendar.kt']
assert {f.name for f in files} == {f.name for f in statistics.glob('*.kt')}
for file in files:
    source = file.read_text()
    expected = source.replace('package cc.baseballmaster.scoring', 'package cc.baseballmaster.scoring.live.statistics', 1)
    if file.name == 'SeasonDates.kt':
        expected = re.sub(r'internal expect class VenueCalendar\(\) \{[^}]*\}\n', '', expected)
    if file.name == 'VenueCalendar.kt':
        expected = expected.replace('actual ', '')
    assert (statistics / file.name).read_text() == expected, file.name
    print(file.stem, sha256(source.encode()).hexdigest())
for variant in ['debug', 'release']:
    name = 'app-release-unsigned.apk' if variant == 'release' else 'app-debug.apk'
    apk = build / 'app/outputs/apk' / variant / name
    with ZipFile(apk) as z:
        assert 'assets/season.json' not in z.namelist(), variant
        dex = b''.join(z.read(n) for n in z.namelist() if n.endswith('.dex'))
    for cls in ['scorekeeper/MainActivity', 'core/MatchEngine', 'scoring/live/MatchEngine', 'scoring/live/Session', 'scoring/rules/LiveScoring', 'scoring/live/statistics/SeasonEngine', 'scoring/live/statistics/PreparedSeason']:
        assert ('Lcc/baseballmaster/' + cls + ';').encode() in dex, (variant, cls)
    for cls in ['scorekeeper/PitchDeskActivity', 'scoring/PitchEngine', 'scorekeeper/SeasonDeviceTest', 'scorekeeper/SeasonLiveFlowTest', 'scoring/ScoringProbe', 'scoring/SeasonEngine', 'scoring/OfflineMatch']:
        assert ('Lcc/baseballmaster/' + cls + ';').encode() not in dex, (variant, cls)
    print(variant, sha256(apk.read_bytes()).hexdigest())
PY
if ! "$emulator"; then exit 0; fi
sdk="$ANDROID_HOME"
adb="$sdk/platform-tools/adb"
manager="$(find "$sdk/cmdline-tools" -path '*/bin/avdmanager' -print | sort | tail -1)"
[[ -x "$manager" ]] || { echo 'Android cmdline-tools unavailable' >&2; exit 1; }
port=5584
serial="emulator-$port"
if "$adb" devices | grep -q "^$serial[[:space:]]"; then
    echo "$serial already in use. Choose an idle machine." >&2
    exit 1
fi
ANDROID_AVD_HOME="$(mktemp -d "$out/temp-avd.XXXXXXXX")"
export ANDROID_AVD_HOME
name="bm-Live-$$"
pid=""
cleanup() {
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
        kill "$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
    fi
    if [[ "$ANDROID_AVD_HOME" == "$out"/temp-avd.* && -f "$ANDROID_AVD_HOME/$name.ini" ]]; then
        "$manager" delete avd -n "$name" || true
    fi
    rmdir "$ANDROID_AVD_HOME" || true
}
trap cleanup EXIT
trap 'exit 130' INT TERM
echo no | "$manager" create avd -n "$name" -k 'system-images;android-31;default;arm64-v8a' -d pixel_5
"$sdk/emulator/emulator" -avd "$name" -port "$port" -no-window -no-audio -no-boot-anim -no-snapshot \
    -memory 2048 -cores 2 -gpu swiftshader >"$out/avd.log" 2>&1 &
pid=$!
live_adb() { "$adb" -s "$serial" "$@" </dev/null; }
for ((i=0;i<120;i++)); do
    kill -0 "$pid" 2>/dev/null || { tail -30 "$out/avd.log" >&2; exit 1; }
    if [[ "$(live_adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 1
done
# Never select an existing or unrelated emulator, even if its port was claimed in between.
[[ "$(live_adb emu avd name | head -1 | tr -d '\r')" == "$name" ]]
[[ "$(live_adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
live_adb shell cmd connectivity airplane-mode enable
live_adb shell svc wifi disable
[[ "$(live_adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
app=cc.baseballmaster.scorekeeper.preview
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
instrument() {
    local scenario="$1" tests="$2" expected="$3"
    live_adb shell am instrument -w -e isolatedLiveAvd yes -e class "$tests" "$runner" | tee "$scenario.log"
    if ! grep -Eq "OK \\($expected tests?\\)" "$scenario.log"; then
        live_adb exec-out run-as "$app" cat cache/live-failure.png > "$scenario-failure.png"
        live_adb exec-out run-as "$app" cat cache/live-failure.xml > "$scenario-failure.xml"
        exit 1
    fi
}
run_scenario() {
    local binary="$2" dir="$out/$1"
    local test=cc.baseballmaster.scorekeeper.LiveScoringFlowTest
    mkdir -p "$dir/screens" "$dir/layout"
    shasum -a 256 "$binary" > "$dir/apk.sha256"
    live_adb install -t -r "$binary"
    local installed screen scene
    installed="$(live_adb shell pm path "$app" | head -1 | cut -c9- | tr -d '\r')"
    live_adb shell sha256sum "$installed" > "$dir/installed.sha256"
    [[ "$(cut -d' ' -f1 "$dir/apk.sha256")" == "$(cut -d' ' -f1 "$dir/installed.sha256")" ]]
    shasum -a 256 "$apk/androidTest/debug/app-debug-androidTest.apk" > "$out/instrumentation.sha256"
    live_adb install -t -r "$apk/androidTest/debug/app-debug-androidTest.apk"
    instrument "$dir/walk" "$test#scoreWalkUndoRedoAndWildPitch" 1
    live_adb shell am force-stop "$app"
    instrument "$dir/restart" "$test#continueAfterProcessRestart" 1
    live_adb logcat -d -s BMLive:I | tee "$dir/device.log"
    live_adb exec-out run-as "$app" cat cache/live-walk.trace > "$dir/walk.trace"
    for scene in ready walk undo redo decision wild reopened next; do
        screen="$dir/screens/android-$scene.png"
        live_adb exec-out run-as "$app" cat "cache/live-$scene.png" > "$screen"
        file "$screen" | grep -F 'PNG image data'
        if [[ "$scene" != decision ]]; then
            live_adb exec-out run-as "$app" cat "cache/live-$scene.xml" > "$dir/layout/$scene.xml"
        fi
    done
    shasum -a 256 "$dir/screens"/android-*.png > "$dir/screens.sha256"
}
if [[ -n "${BM_BASELINE_APK:-}" ]]; then
    run_scenario before "$BM_BASELINE_APK"
    [[ "$(live_adb emu avd name | head -1 | tr -d '\r')" == "$name" ]]
    live_adb shell pm clear "$app" | grep -F 'Success'
    live_adb logcat -c
fi
run_scenario after "$apk/debug/app-debug.apk"
pkg=cc.baseballmaster.scorekeeper
storage="$pkg.StorageTest#pitchReopenIdempotencyConflictAndRollback,$pkg.StorageTest#correctionDraftAuditAndOperationCommitTogetherWithRollbackAndRetry"
rulings="$pkg.SamePlayFlowTest#oneOfTwoRunsPrecedesThirdOutThenCorrectOrderFromHistory,$pkg.AdditionalRulingFlowTest#walkOffClipsDoubleAndConfirmsBeforeEnding"
instrument "$out/after/regressions" "$storage,$rulings" 4
live_adb exec-out cat "/sdcard/Android/data/$app/files/090-third-out-order.png" > "$out/after/screens/android-third-out.png"
file "$out/after/screens/android-third-out.png" | grep -F 'PNG image data'
shasum -a 256 "$out/after/screens"/android-*.png > "$out/after/screens.sha256"
checks=("$out")
if [[ -n "${BM_BASELINE_APK:-}" ]]; then checks+=(--before); fi
if "$before_kmp"; then checks+=(--before-kmp); fi
python3 scripts/android/check-live-scoring.py "${checks[@]}" | tee "$out/trace-layout.txt"
