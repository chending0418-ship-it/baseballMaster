#!/bin/bash
# The App target runs this before Swift compilation. The framework is linked
# statically and never embedded in the application bundle.
set -euo pipefail
cd "$(dirname "$0")/../.."
case "$PLATFORM_NAME" in
    iphoneos) target=IosArm64; slice=ios-arm64 ;;
    iphonesimulator) target=IosSimulatorArm64; slice=ios-arm64-simulator ;;
    *) echo "error: Unsupported ScoringKit platform: $PLATFORM_NAME" >&2; exit 1 ;;
esac
case "$CONFIGURATION" in
    Debug) variant=debugFramework ;;
    Release) variant=releaseFramework ;;
    *) echo "error: Unsupported ScoringKit configuration: $CONFIGURATION" >&2; exit 1 ;;
esac

# Only the historical, copied verification projects supply their own expanded
# XCFramework. Use the specified slice for both Swift and the linker.
if [[ "$SRCROOT" == "$PWD"/output/kmp-*/* && "${FRAMEWORK_SEARCH_PATHS:-}" == */ScoringKit.xcframework/* ]]; then
    kit="${FRAMEWORK_SEARCH_PATHS%%/ScoringKit.xcframework/*}"
    kit="$PWD/output/kmp-${kit##*/output/kmp-}/ScoringKit.xcframework/$slice/ScoringKit.framework"
else
    studio="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    if [[ -z "${JAVA_HOME:-}" && -x "$studio/bin/java" ]]; then export JAVA_HOME="$studio"; fi
    export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/output/cache/kmp-gradle}"
    export KONAN_DATA_DIR="${KONAN_DATA_DIR:-$PWD/output/cache/kmp-native}"
    module=shared/scoring-engine
    args=(-p "$module" --console plain --max-workers="${BM_KMP_WORKERS:-2}" -PliveScoring=enabled)
    # Reuse a matching locally installed distribution, including on offline builds.
    version=$(awk -F'"' '/kotlin\("multiplatform"\) version/ {print $4}' "$module/build.gradle.kts")
    native="${KOTLIN_NATIVE_HOME:-$KONAN_DATA_DIR/kotlin-native-prebuilt-macos-aarch64-$version}"
    if [[ -x "$native/bin/kotlinc-native" ]]; then
        args+=("-Pkotlin.native.home=$native")
    fi
    ./android/gradlew "${args[@]}" "link${CONFIGURATION}Framework${target}"
    kit="output/kmp-live/bin/i${target#I}/$variant/ScoringKit.framework"
fi

for api in LiveScoring SeasonEngine PreparedSeason; do
    if [[ ! -s "$kit/ScoringKit" ]] || ! grep -q "@interface ScoringKit$api " "$kit/Headers/ScoringKit.h"; then
        echo "error: Missing $api API in $kit. Rebuild the framework from this checkout." >&2
        exit 1
    fi
done
# Do not touch unchanged headers or binaries during incremental Xcode builds.
mkdir -p "$BUILT_PRODUCTS_DIR/ScoringKit.framework"
/usr/bin/rsync -rlc "$kit/" "$BUILT_PRODUCTS_DIR/ScoringKit.framework/"
