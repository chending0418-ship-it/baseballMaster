#!/bin/bash
# Verify only synthetic data. The normal Gradle output, running devices and saved AVDs stay untouched.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
BM_KMP_ROOT="$(cd "${BM_KMP_ROOT:-$root}" && pwd)"
export BM_KMP_ROOT
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
out="$root/output/kmp-d/android"
mkdir -p "$out"
gradle=(scripts/android/gradle.sh --project-cache-dir "$out/project-cache" --max-workers=2 --console plain --no-daemon -PpitchesD=enabled)
device=false
for arg in "$@"; do
    case "$arg" in
        --emulator) device=true ;;
        --offline) gradle+=(--offline) ;;
        *) echo "Usage: $0 [--offline] [--emulator]" >&2; exit 2 ;;
    esac
done

jar="$BM_KMP_ROOT/output/kmp-d/libs/scoring-engine-jvm.jar"
fixture="$BM_KMP_ROOT/contracts/pitches-d"
[[ -f "$jar" && -d "$fixture" ]] || { echo 'Build the D JVM library and its scenarios first.' >&2; exit 1; }
sources() {
    shasum -a 256 "$jar" "$root"/android/{,app/,core/}build.gradle.kts \
        "$root"/scripts/android/{gradle,verify-pitches}.sh "$root/android/app/src/pitchesD/AndroidManifest.xml" \
        "$root/android/app/src/main/java/cc/baseballmaster/scorekeeper"/{MainActivity,ProductComponents}.kt
    find "$root"/android/{app,core}/src/pitchesD* "$fixture" -type f \( -name '*.kt' -o -name '*.json' \) -print | LC_ALL=C sort |
        while IFS= read -r source; do shasum -a 256 "$source"; done
}
sources | tee "$out/build-inputs.txt"
"${gradle[@]}" :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest \
    :core:test --tests '*PitchDeskTest' --rerun 2>&1 | tee "$out/build.log"
apk="$out/build/app/outputs/apk"
for variant in debug release; do
    file="$apk/$variant/app-$variant.apk"
    wc -c "$file"
    shasum -a 256 "$file"
done | tee "$out/apks.txt"
verify_inputs() {
    sources > "$out/end-inputs.txt"
    cmp "$out/build-inputs.txt" "$out/end-inputs.txt" || { echo 'Input changed. Run verification again.' >&2; exit 1; }
}
verify_inputs
if ! "$device"; then exit 0; fi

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
name="bm-Pitches-$$"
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
pitch_adb() { "$adb" -s "$serial" "$@" </dev/null; }
for ((i=0;i<120;i++)); do
    kill -0 "$pid" 2>/dev/null || { tail -30 "$out/avd.log" >&2; exit 1; }
    if [[ "$(pitch_adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 1
done
# Never select an existing or unrelated emulator, even if its port was claimed in between.
[[ "$(pitch_adb emu avd name | head -1 | tr -d '\r')" == "$name" ]]
[[ "$(pitch_adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
pitch_adb shell cmd connectivity airplane-mode enable
pitch_adb shell svc wifi disable
[[ "$(pitch_adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
pitch_adb install -t "$apk/debug/app-debug.apk"
pitch_adb install -t "$apk/androidTest/debug/app-debug-androidTest.apk"
app=cc.baseballmaster.scorekeeper.preview.pitchesd
pitch_adb shell am instrument -w -e isolatedPitchAvd yes -e class cc.baseballmaster.scorekeeper.PitchDeskDeviceTest \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/instrumentation.log"
pitch_adb logcat -d -s BMPitch:I | tee "$out/device.log"
if ! grep -Fq 'OK (1 test)' "$out/instrumentation.log"; then
    pitch_adb exec-out run-as "$app" cat cache/android-failure.png > "$out/failure.png"
    pitch_adb exec-out run-as "$app" cat cache/android-failure.xml > "$out/failure.xml"
    exit 1
fi
expected="$(python3 -c 'import json,sys; print(len(json.load(open(sys.argv[1]))))' "$fixture/cases.json")"
[[ "$(grep -c 'BM_PITCH ' "$out/device.log")" == "$expected" ]]
grep -Fq 'BM_DESK cases=' "$out/device.log"
verify_inputs
mkdir -p "$out/../screens"
for page in ready decision wild review corrected undo next timing timing-result walkoff final reopened; do
    screen="$out/../screens/android-$page.png"
    pitch_adb exec-out run-as "$app" cat "cache/android-$page.png" > "$screen"
    file "$screen" | grep -F 'PNG image data'
done
shasum -a 256 "$out/../screens"/android-*.png > "$out/screens.txt"
cp "$out/build-inputs.txt" "$out/inputs.txt"
