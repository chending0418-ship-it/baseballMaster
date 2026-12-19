#!/bin/bash
# A Release Kotlin/Native framework, Swift -O and one disposable simulator.
set -euo pipefail
cd "$(dirname "$0")/../.."
out="$PWD/output/kmp-c"
kit="$out/XCFrameworks/release/ScoringKit.xcframework/ios-arm64-simulator"
test -d "$kit" || { echo 'Run scripts/kmp/build.sh stats first.' >&2; exit 1; }
xcrun --sdk iphonesimulator swiftc -O -target arm64-apple-ios16.0-simulator \
    -sdk "$(xcrun --sdk iphonesimulator --show-sdk-path)" -F "$kit" -framework ScoringKit \
    scripts/kmp/SeasonBenchmark.swift -o "$out/SeasonBenchmark"
device="$(xcrun simctl create "BM-season-timing-$$" com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro "com.apple.CoreSimulator.SimRuntime.iOS-${BM_IOS_RUNTIME:-26-2}")"
finish_timing() {
    xcrun simctl shutdown "$device" >/dev/null 2>&1 || true
    xcrun simctl delete "$device"
}
trap finish_timing EXIT
trap 'exit 130' INT TERM
xcrun simctl bootstatus "$device" -b > "$out/bench-boot.log"
# Wait for the newly created simulator's initial migrations, then use the same
# simulator and binary for both requests. Each process warms up independently.
sleep 15
for mode in summary full; do
    xcrun simctl spawn "$device" "$out/SeasonBenchmark" "$PWD/contracts/statistics-c/season.json" "--$mode" \
        2>&1 | tee "$out/bench-apple-$mode.log"
    grep -q '^BM_BENCH ' "$out/bench-apple-$mode.log"
done
