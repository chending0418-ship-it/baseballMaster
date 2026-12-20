#!/bin/bash
# Verify only synthetic data. The normal Gradle output, running devices and saved AVDs stay untouched.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
BM_KMP_ROOT="$(cd "${BM_KMP_ROOT:-$root}" && pwd)"
export BM_KMP_ROOT
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
out="$root/output/kmp-c/android"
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

jar="$BM_KMP_ROOT/output/kmp-c/libs/scoring-engine-jvm.jar"
fixture="$BM_KMP_ROOT/contracts/statistics-c"
mkdir -p "$out/../screens"
{
    shasum -a 256 "$jar" "$fixture"/{season,legacy}.json "$BM_KMP_ROOT/contracts/scoring-ab/pilot.json"
    shasum -a 256 "$root"/android/{,app/,core/}build.gradle.kts "$root/scripts/android/verify-season-statistics.sh" \
        "$root/android/app/src/main/java/cc/baseballmaster/scorekeeper"/{MainActivity,StatisticsScreen,ProductComponents,AnalysisScreen}.kt \
        "$root/android/app/src/classicStatistics/kotlin/cc/baseballmaster/scorekeeper/StatisticsTab.kt" \
        "$root/android/core/src/main/kotlin/cc/baseballmaster/core/AnalysisSource.kt"
    find "$root"/android/{app,core}/src/statisticsC* -type f -name '*.kt' -print | LC_ALL=C sort |
        while IFS= read -r source; do shasum -a 256 "$source"; done
} | tee "$out/build-inputs.txt"
"${gradle[@]}" -PstatisticsC=enabled :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest \
    2>&1 | tee "$out/build.log"
"${gradle[@]}" -PstatisticsC=enabled :core:test --tests '*SeasonScopeTest' --tests '*SeasonStatisticsTest' \
    --tests '*SeasonStatisticsParityTest' --rerun 2>&1 | tee "$out/jvm.log"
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
name="bm-Season-$$"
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
season_adb() { "$adb" -s "$serial" "$@" </dev/null; }
for ((i=0;i<120;i++)); do
    kill -0 "$pid" 2>/dev/null || { tail -30 "$out/avd.log" >&2; exit 1; }
    if [[ "$(season_adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 1
done
# Never select an existing or unrelated emulator, even if its port was claimed in between.
[[ "$(season_adb emu avd name | head -1 | tr -d '\r')" == "$name" ]]
[[ "$(season_adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
season_adb shell cmd connectivity airplane-mode enable
season_adb shell svc wifi disable
[[ "$(season_adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
apk="$out/build/app/outputs/apk"
season_adb install -t "$apk/debug/app-debug.apk"
season_adb install -t "$apk/androidTest/debug/app-debug-androidTest.apk"
app=cc.baseballmaster.scorekeeper.preview
season_adb shell am instrument -w -e isolatedSeasonAvd yes -e class cc.baseballmaster.scorekeeper.SeasonDeviceTest \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/instrumentation.log"
season_adb logcat -d -s BMSeason:I | tee "$out/device.log"
if ! grep -Fq 'OK (1 test)' "$out/instrumentation.log"; then
    season_adb exec-out run-as "$app" cat cache/android-failure.png > "$out/failure.png"
    season_adb exec-out run-as "$app" cat cache/android-failure.xml > "$out/failure.xml"
    exit 1
fi
[[ "$(grep -c 'BM_SEASON ' "$out/device.log")" == 7 ]]
shasum -a 256 -c "$out/build-inputs.txt"
cp "$out/build-inputs.txt" "$out/inputs.txt"
for page in filter cup empty player contacts standings teams missing classic; do
    season_adb exec-out run-as "$app" cat "cache/android-$page.png" > "$out/../screens/android-$page.png"
    file "$out/../screens/android-$page.png" | grep -F 'PNG image data'
done
for scope in player team; do
    season_adb exec-out run-as "$app" cat "cache/android-$scope.pdf" > "$out/android-$scope.pdf"
    file "$out/android-$scope.pdf" | grep -F 'PDF document'
done
