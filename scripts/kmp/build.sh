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
if [[ "$mode" == pitches* ]]; then out=output/kmp-d; fi
if [[ "$mode" == season-play* ]]; then out=output/kmp-season-play; fi
mkdir -p "$out"
args=(--max-workers="${BM_KMP_WORKERS:-2}" --console plain -p "$module")
if [[ "$mode" == stats* ]]; then args+=(-PstatisticsC=enabled); fi
if [[ "$mode" == pitches* ]]; then args+=(-PpitchesD=enabled); fi
if [[ "$mode" == season-play* ]]; then args+=(-PseasonPlay=enabled); fi
case "$mode" in
    jvm|stats-jvm|pitches-jvm|season-play-jvm) targets=(jvmJar jvmTest) ;;
    stats-bench) targets=(jvmJar measureSeason) ;;
    all|stats|pitches|season-play) targets=(jvmJar jvmTest assembleScoringKitReleaseXCFramework linkDebugTestIosSimulatorArm64) ;;
    *) echo "Usage: $0 [all|jvm|stats|stats-jvm|stats-bench|pitches|pitches-jvm|season-play|season-play-jvm] [--offline]" >&2; exit 2 ;;
esac
if [[ "$#" -gt 2 || ( "$#" -eq 2 && "$2" != "--offline" ) ]]; then
    echo "Usage: $0 [all|jvm|stats|stats-jvm|stats-bench|pitches|pitches-jvm|season-play|season-play-jvm] [--offline]" >&2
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
files=(contracts/scoring-ab/pilot.json contracts/statistics-c/{season,legacy}.json
       "$module"/build.gradle.kts "$module"/settings.gradle.kts "$module"/gradle.properties
       "$out/libs/scoring-engine-jvm.jar")
while IFS= read -r source; do
    if [[ "$mode" == pitches* && "$source" == */seasonPlay*/* ]]; then continue; fi
    files+=("$source")
done < <(find "$module/src" -name '*.kt' -type f | LC_ALL=C sort)
if [[ "$mode" == pitches* || "$mode" == season-play* ]]; then files+=(contracts/pitches-d/cases.json); fi
if [[ "$mode" == season-play* ]]; then files+=(contracts/season-play/series.json); fi
if [[ "$mode" == all || "$mode" == stats || "$mode" == pitches || "$mode" == season-play ]]; then
    kit="$out/XCFrameworks/release/ScoringKit.xcframework"
    files+=("$kit"/ios-arm64/ScoringKit.framework/ScoringKit
            "$kit"/ios-arm64-simulator/ScoringKit.framework/ScoringKit)
fi
shasum -a 256 "${files[@]}" | tee "$out/$mode.sha256"
