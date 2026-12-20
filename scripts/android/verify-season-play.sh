#!/bin/bash
# Verify only synthetic data. The normal Gradle output, running devices and saved AVDs stay untouched.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
BM_KMP_ROOT="$(cd "${BM_KMP_ROOT:-$root}" && pwd)"
export BM_KMP_ROOT
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
out="$root/output/kmp-season-play/android"
mkdir -p "$out"
gradle=(scripts/android/gradle.sh --project-cache-dir "$out/project-cache" --max-workers=1 --console plain --no-daemon -PseasonPlay=enabled)
device=false
for arg in "$@"; do
    case "$arg" in
        --emulator) device=true ;;
        --offline) gradle+=(--offline) ;;
        *) echo "Usage: $0 [--offline] [--emulator]" >&2; exit 2 ;;
    esac
done

jar="$BM_KMP_ROOT/output/kmp-season-play/libs/scoring-engine-jvm.jar"
fixture="$BM_KMP_ROOT/contracts/season-play"
[[ -f "$jar" && -d "$fixture" ]] || { echo 'Build the offline JVM library and its series first.' >&2; exit 1; }
sources() {
    shasum -a 256 "$jar" "$root"/android/{,app/,core/}build.gradle.kts \
        "$root"/scripts/android/{gradle,verify-season-play}.sh "$root/android/app/src/seasonPlay/AndroidManifest.xml" \
        "$fixture/series.json"
    find "$root"/android/app/src/seasonPlay{,AndroidTest} -type f \( -name '*.kt' -o -name '*.json' \) -print | LC_ALL=C sort |
        while IFS= read -r source; do shasum -a 256 "$source"; done
}
sources | tee "$out/build-inputs.txt"
"${gradle[@]}" :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest 2>&1 | tee "$out/build.log"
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
port=5586
serial="emulator-$port"
if "$adb" devices | grep -q "^$serial[[:space:]]"; then
    echo "$serial already in use. Choose an idle machine." >&2
    exit 1
fi
ANDROID_AVD_HOME="$(mktemp -d "$out/temp-avd.XXXXXXXX")"
export ANDROID_AVD_HOME
name="bm-OfflineGame-$$"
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
series_adb() { "$adb" -s "$serial" "$@" </dev/null; }
for ((i=0;i<120;i++)); do
    kill -0 "$pid" 2>/dev/null || { tail -30 "$out/avd.log" >&2; exit 1; }
    if [[ "$(series_adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 1
done
# Never select an existing or unrelated emulator, even if its port was claimed in between.
[[ "$(series_adb emu avd name | head -1 | tr -d '\r')" == "$name" ]]
[[ "$(series_adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
series_adb shell cmd connectivity airplane-mode enable
series_adb shell svc wifi disable
[[ "$(series_adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
series_adb install -t "$apk/debug/app-debug.apk"
series_adb install -t "$apk/androidTest/debug/app-debug-androidTest.apk"

app=cc.baseballmaster.scorekeeper.preview.seasonplay
for leg in start resume; do
    series_adb shell am instrument -w -e isolatedSeries "$leg" \
        -e class cc.baseballmaster.scorekeeper.OfflineTrialDeviceTest \
        "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/instrument-$leg.log"
    series_adb logcat -d -s BMGame:I > "$out/device.log"
    grep -Fq 'OK (1 test)' "$out/instrument-$leg.log"
    series_adb exec-out run-as "$app" cat "no_backup/trace-$leg.json" > "$out/trace-$leg.json"
    series_adb exec-out run-as "$app" cat no_backup/internal-match.record > "$out/$leg.record"
    if [[ "$leg" == resume ]]; then
        series_adb exec-out run-as "$app" cat no_backup/step-by-step/internal-match.record > "$out/single.record"
        series_adb exec-out run-as "$app" cat no_backup/step-by-step/trace.json > "$out/trace-single.json"
        cmp "$out/resume.record" "$out/single.record"
    fi
    series_adb shell am force-stop "$app"
    [[ -z "$(series_adb shell pidof "$app" | tr -d '\r' || true)" ]]
done
cat "$out/device.log"
python3 - "$out" "$fixture/series.json" <<'PY'
import hashlib, json, pathlib, re, sys

root = pathlib.Path(sys.argv[1])
series = json.loads(pathlib.Path(sys.argv[2]).read_text())
log = (root / "device.log").read_text()
owners = re.findall(r"BM_OWNER leg=(start|resume) pid=(\d+) writes=(\d+) count=(\d+) digest=([0-9a-f]{64})", log)
assert len(owners) == 2 and owners[0][1] != owners[1][1], owners
trace = []
for leg, _, writes, count, digest in owners:
    assert hashlib.sha256((root / f"{leg}.record").read_bytes()).hexdigest() == digest
    data = json.loads((root / f"trace-{leg}.json").read_text())
    assert len(data) == int(count)
    trace.extend(data)
results = re.findall(r"BM_GAME (\S+) (\{.*\})", log)
assert [(key, json.loads(value)) for key, value in results] == [(x["name"], x["expected"]) for x in series]
assert sum(int(o[2]) for o in owners) == sum(bool(x["request"]["steps"]) for x in series)
assert len(trace) == sum(len(x["request"]["steps"]) for x in series)
assert trace == json.loads((root / "trace-single.json").read_text())
assert f"BM_SINGLE commits={len(trace)} restored=1 retries=1 trace=equal record=equal" in log
(root / "trace.json").write_text(json.dumps(trace, ensure_ascii=False, separators=(",", ":")))
print(f"Verified {len(results)} stages, {len(trace)} operations in 2 processes")
PY
verify_inputs
cp "$out/build-inputs.txt" "$out/inputs.txt"
shasum -a 256 "$out"/{*.record,trace*.json,device.log} > "$out/evidence.txt"
