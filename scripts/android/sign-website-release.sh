#!/bin/bash
# Run only after verifying the ordinary Release build. No Gradle task receives secrets.
set -euo pipefail
set +x
umask 077
cd "$(dirname "$0")/../.."
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
tools="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/37.0.0"
unsigned=output/cache/android/build/app/outputs/apk/release/app-release-unsigned.apk
key="${BM_ANDROID_KEYSTORE:-$HOME/Library/Application Support/BaseballMaster/AndroidSigning/scorekeeper-prod.p12}"
lineage="$(dirname "$key")/scorekeeper.lineage"
expected=7a2a4d34c57a494a68a653a196344e95b6fa6b5cf103b8696ea645da497db257
[[ -s "$unsigned" && -f "$key" ]]
[[ "$(shasum -a 256 "$lineage" | awk '{print $1}')" == 37518159bc42f37a1ab6210fac0cb52329f350a8e6167691364cf95a6080ab13 ]]
meta="$("$tools/aapt" dump badging "$unsigned")"
grep -Fq "package: name='cc.baseballmaster.scorekeeper.preview' " <<< "$meta"
grep -q "^sdkVersion:'31'" <<< "$meta"
grep -q "^application-label:'棒球比赛记录大师'" <<< "$meta"
if grep -q 'application-debuggable\|testOnly' <<< "$meta"; then exit 1; fi
version=$(sed -n "s/^package: .*versionName='\([0-9.]*\)'.*/\1/p" <<< "$meta")
build=$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" <<< "$meta")
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$build" =~ ^[1-9][0-9]*$ ]]
grep -Fq "versionName = \"$version\"" android/app/build.gradle.kts
grep -Eq "^[[:space:]]*versionCode = $build$" android/app/build.gradle.kts
base="output/releases/android/$version"
dest="$base/build$build"
if [[ -e "$dest" ]]; then echo "Existing release, stopping: $dest" >&2; exit 1; fi
mkdir -p "$base"
temp=$(mktemp -d "$base/.sign-XXXXXX")
trap 'rm -f "$temp/$name" "$temp/SHA256SUMS.txt"; rmdir "$temp" 2>/dev/null || true' EXIT
name="BaseballMaster-Android-$version-build$build.apk"
"$tools/zipalign" -c -P 16 4 "$unsigned"
security find-generic-password -a android-production -s cc.baseballmaster.scorekeeper.signing -w |
    "$tools/apksigner" sign --ks "$key" --ks-key-alias scorekeeper --ks-pass stdin \
        --lineage "$lineage" --rotation-min-sdk-version 28 \
        --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true \
        --v4-signing-enabled false --out "$temp/$name" "$unsigned"
check="$("$tools/apksigner" verify --print-certs "$temp/$name")"
[[ "$(awk '/certificate SHA-256 digest:/ {print $NF}' <<< "$check")" == "$expected" ]]
"$tools/apksigner" lineage --in "$temp/$name" --print-certs | grep -F '4650d21abc9b00b6b38270404ec15ba20e9b4fba285efc027e91c0a6a290b98b' >/dev/null
"$tools/zipalign" -c -P 16 4 "$temp/$name"
(cd "$temp" && shasum -a 256 "$name" > SHA256SUMS.txt && shasum -a 256 -c SHA256SUMS.txt)
mkdir "$dest"
mv "$temp/$name" "$temp/SHA256SUMS.txt" "$dest/"
echo "$dest/$name"
