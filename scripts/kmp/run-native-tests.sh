#!/bin/bash
# Run the Kotlin/Native test executable in a fresh simulator, never a user's booted device.
set -euo pipefail
cd "$(dirname "$0")/../.."
out="$PWD/output/kmp-ab"
case "${1:-all}" in
    stats) out="$PWD/output/kmp-c" ;;
    pitches) out="$PWD/output/kmp-d" ;;
    season-play) out="$PWD/output/kmp-season-play" ;;
    all) ;;
    *) echo "Usage: $0 [all|stats|pitches|season-play]" >&2; exit 2 ;;
esac
executable="$out/bin/iosSimulatorArm64/debugTest/test.kexe"
test -x "$executable" || { echo 'Build linkDebugTestIosSimulatorArm64 first.' >&2; exit 1; }
device="$(xcrun simctl create "BM-KMP-unit-$$" com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro "com.apple.CoreSimulator.SimRuntime.iOS-${BM_IOS_RUNTIME:-26-2}")"
dispose_probe_device() {
    xcrun simctl shutdown "$device" >/dev/null 2>&1 || true
    xcrun simctl delete "$device"
}
trap dispose_probe_device EXIT
trap 'exit 130' INT TERM
xcrun simctl boot "$device"
SIMCTL_CHILD_BM_FIXTURES="$PWD/contracts/fixtures" xcrun simctl spawn "$device" "$executable" 2>&1 | tee "$out/native-tests.log"
grep -Eq '\[ +PASSED +\] [1-9][0-9]* tests?' "$out/native-tests.log"
