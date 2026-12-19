#!/bin/bash
# Build only the detached scoring experiment. No Android app or Xcode project is configured here.
set -euo pipefail
cd "$(dirname "$0")/../.."
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/output/cache/kmp-gradle}"
export KONAN_DATA_DIR="${KONAN_DATA_DIR:-$PWD/output/cache/kmp-native}"
module=shared/scoring-engine
out=output/kmp-ab
mode="${1:-all}"
if [[ "$mode" == stats* ]]; then out=output/kmp-c; fi
mkdir -p "$out"
args=(--max-workers=2 --console plain -p "$module")
if [[ "$mode" == stats* ]]; then args+=(-PstatisticsC=enabled); fi
case "$mode" in
    jvm|stats-jvm) targets=(jvmJar jvmTest) ;;
    stats-bench) targets=(jvmJar measureSeason) ;;
    all|stats) targets=(jvmJar jvmTest assembleScoringKitReleaseXCFramework linkDebugTestIosSimulatorArm64) ;;
    *) echo "Usage: $0 [all|jvm|stats|stats-jvm|stats-bench] [--offline]" >&2; exit 2 ;;
esac
if [[ "$#" -gt 2 || ( "$#" -eq 2 && "$2" != "--offline" ) ]]; then
    echo "Usage: $0 [all|jvm|stats|stats-jvm|stats-bench] [--offline]" >&2
    exit 2
fi
if [[ "${2:-}" == --offline ]]; then args+=(--offline); fi
# An explicitly supplied Native installation must match the Gradle plugin.
if [[ -n "${KOTLIN_NATIVE_HOME:-}" ]]; then
    test -x "$KOTLIN_NATIVE_HOME/bin/kotlinc-native"
    version="$(JAVA_HOME="$JAVA_HOME" "$KOTLIN_NATIVE_HOME/bin/kotlinc-native" -version 2>&1)"
    grep -Eq '(^|[^0-9.])2\.5\.0([^0-9.]|$)' <<<"$version" || { echo "$version" >&2; exit 1; }
    args+=("-Pkotlin.native.home=$KOTLIN_NATIVE_HOME")
fi
./android/gradlew "${args[@]}" "${targets[@]}" 2>&1 | tee "$out/build-$mode.log"
files=(contracts/scoring-ab/pilot.json contracts/statistics-c/{season,legacy}.json "$module"/src/*/kotlin/cc/baseballmaster/scoring/*.kt
       "$module"/build.gradle.kts "$module"/settings.gradle.kts "$module"/gradle.properties
       "$out/libs/scoring-engine-jvm.jar")
if [[ "$mode" == all || "$mode" == stats ]]; then
    kit="$out/XCFrameworks/release/ScoringKit.xcframework"
    files+=("$kit"/ios-arm64/ScoringKit.framework/ScoringKit
            "$kit"/ios-arm64-simulator/ScoringKit.framework/ScoringKit)
fi
shasum -a 256 "${files[@]}" | tee "$out/$mode.sha256"
