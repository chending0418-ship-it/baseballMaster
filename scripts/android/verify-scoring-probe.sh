#!/bin/bash
# Verify only synthetic data. The normal Gradle output, running devices and saved AVDs stay untouched.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
BM_KMP_ROOT="$(cd "${BM_KMP_ROOT:-$root}" && pwd)"
export BM_KMP_ROOT
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
out="$root/output/kmp-ab/android"
mkdir -p "$out"
gradle=(scripts/android/gradle.sh --max-workers=2 --console plain)
device=false
for arg in "$@"; do
    case "$arg" in
        --emulator) device=true ;;
        --offline) gradle+=(--offline) ;;
        *) echo "Usage: $0 [--offline] [--emulator]" >&2; exit 2 ;;
    esac
done

jar="$BM_KMP_ROOT/output/kmp-ab/libs/scoring-engine-jvm.jar"
fixture="$BM_KMP_ROOT/contracts/scoring-ab/pilot.json"
if [[ ! -f "$jar" || ! -f "$fixture" ]]; then
    echo "Build the scoring-engine JVM jar first. Expected $jar and $fixture." >&2
    exit 1
fi
shasum -a 256 "$jar" "$fixture" | tee "$out/build-inputs.txt"

# Keep the same task graph for both APK measurements. Repeats may use Gradle's incremental cache.
for mode in baseline enabled; do
    { time -p "${gradle[@]}" "-PscoringProbe=$mode" :app:assembleDebug :app:assembleRelease; } 2>&1 | tee "$out/$mode-build.log"
    for variant in debug release; do
        apk="$out/$mode/build/app/outputs/apk/$variant/app-$variant.apk"
        wc -c "$apk"
        shasum -a 256 "$apk"
    done | tee "$out/$mode-size.txt"
done
# Reproduce the native reference checks and the shared probe in one JVM run.
test_args=()
for suite in Build38PlayDecisionTest HistorySafetyTest HistorySubstitutionParityTest \
    LocalScoringRuleParityTest PerformanceParityTest PitchParityTest ScoringParityTest \
    ScoringProbeTest SeasonStatisticsParityTest SeasonStatisticsTest; do
    test_args+=(--tests "cc.baseballmaster.core.$suite")
done
"${gradle[@]}" -PscoringProbe=enabled :core:test "${test_args[@]}" --rerun \
    2>&1 | tee "$out/jvm.log"
if ! "$device"; then exit 0; fi

"${gradle[@]}" -PscoringProbe=enabled :app:assembleDebugAndroidTest 2>&1 | tee "$out/androidTest-build.log"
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
name="bm-AB-$$"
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
probe_adb() { "$adb" -s "$serial" "$@" </dev/null; }
for ((i=0;i<120;i++)); do
    kill -0 "$pid" 2>/dev/null || { tail -30 "$out/avd.log" >&2; exit 1; }
    if [[ "$(probe_adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 1
done
# Never select an existing or unrelated emulator, even if its port was claimed in between.
[[ "$(probe_adb emu avd name | head -1 | tr -d '\r')" == "$name" ]]
[[ "$(probe_adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
probe_adb shell cmd connectivity airplane-mode enable
probe_adb shell svc wifi disable
[[ "$(probe_adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
enabled="$out/enabled/build/app/outputs/apk"
probe_adb install -t "$enabled/debug/app-debug.apk"
probe_adb install -t "$enabled/androidTest/debug/app-debug-androidTest.apk"
app=cc.baseballmaster.scorekeeper.preview
probe_adb shell am instrument -w -e class cc.baseballmaster.scorekeeper.ScoringProbeDeviceTest \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/instrumentation.log"
probe_adb logcat -d -s BMScoringProbe:I | tee "$out/device.log"
grep -Fq 'OK (1 test)' "$out/instrumentation.log"
# A build without --emulator must never relabel an earlier device run.
shasum -a 256 -c "$out/build-inputs.txt"
cp "$out/build-inputs.txt" "$out/inputs.txt"

# Compare packaging/startup, not scoring latency. Both APKs keep the original home screen.
# Alternate order to limit time bias. Discard the first launch after each installation.
for mode in baseline enabled; do : > "$out/$mode-startup.log"; done
for round in 1 2 3 4; do
    if (( round % 2 )); then order=(baseline enabled); else order=(enabled baseline); fi
    for mode in "${order[@]}"; do
        probe_adb install -t -r "$out/$mode/build/app/outputs/apk/release/app-release.apk"
        for attempt in warmup 1 2; do
            echo "$mode round=$round attempt=$attempt"
            launch="$(probe_adb shell am start -W -S -n "$app/cc.baseballmaster.scorekeeper.MainActivity")"
            echo "$launch"
            grep -Fq 'Status: ok' <<< "$launch"
            grep -Fq 'LaunchState: COLD' <<< "$launch"
            grep -Fq 'TotalTime:' <<< "$launch"
            sleep 1
            probe_adb shell dumpsys meminfo "$app" | awk '/TOTAL PSS:/ {print}'
        done | tee -a "$out/$mode-startup.log"
    done
done
