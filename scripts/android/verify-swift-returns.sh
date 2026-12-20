#!/bin/bash
# Fresh synthetic Android producer -> independent desktop Swift reference -> Android.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
target="$root/output/kmp-g"
mkdir -p "$target"
out="$(mktemp -d "$target/swift-returns.XXXXXXXX")"
echo "Results in $out"
export BM_SWIFT_COMMAND_OUTPUT="$out/commands" BM_SWIFT_WIRE_OUTPUT="$out/packets" BM_SWIFT_SESSION_OUTPUT="$out/sessions"
gradle=(scripts/android/gradle.sh --offline --no-daemon --max-workers=1 --console plain
    --project-cache-dir "$root/output/kmp-d/android/default-project-cache")
results="$root/output/cache/android/build/core/test-results"
mkdir -p "$out/tests"
sources() {
    shasum -a 256 android/{,core/}build.gradle.kts scripts/android/{gradle.sh,swift-{core,wire}-check.py,verify-swift-returns.sh}
    shasum -a 256 shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules/{LiveScoring,MatchEngine,LineupReplay,PitchDecision,BattingDecision,PitcherInningUsage,RunAdjudication,HalfInningRuns}.kt
    find android/core/src/{main,test} contracts/fixtures/android-parity scripts/android/swift-{wire,core} -type f \
        \( -name '*.kt' -o -name '*.bmbackup' -o -name '*.json' -o -name '*.swift' \) -print0 |
        xargs -0 shasum -a 256 | LC_ALL=C sort
}
sources > "$out/inputs.txt"
"${gradle[@]}" :core:test --rerun --tests '*AppleWireFixtureExportTest' --tests '*AppleCommandScenarioExportTest' \
    --tests '*ScoringParityTest' --tests '*AppleStateProjectionTest' --tests '*LocalScoringRuleParityTest' 2>&1 | tee "$out/producer.log"
cp "$results/test/"*.xml "$out/tests/"
scenario=(python3 scripts/android/swift-core-check.py --scenario-directory "$out/commands/scenarios" --output "$out/scenario")
wire=(python3 scripts/android/swift-wire-check.py --input-directory "$out/packets" --output "$out/codable")
if [[ "$#" == 2 && "$1" == --reference-build ]]; then
    scenario+=(--reference-build "$2/scenario")
    wire+=(--reference-build "$2/codable")
elif [[ "$#" != 0 ]]; then
    echo "Usage: $0 [--reference-build path-to-previous-Swift-build]" >&2
    exit 2
fi
"${scenario[@]}" 2>&1 | tee "$out/scenario.log"
"${wire[@]}" 2>&1 | tee "$out/codable.log"
binary="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["binary"])' "$out/scenario/binary.json")"
"${gradle[@]}" :core:swiftWireTest --rerun :core:swiftCommandStateTest --rerun :core:swiftSessionTest --rerun --continue \
    "-PswiftWireDirectory=$out/codable" "-PswiftCommandDirectory=$out/scenario" "-PswiftCoreBinary=$binary" 2>&1 | tee "$out/gradle.log"
cp "$results"/swift*Test/*.xml "$out/tests/"
sources > "$out/end-inputs.txt"
cmp "$out/inputs.txt" "$out/end-inputs.txt"
python3 - "$out" <<'PY' | tee "$out/summary.txt"
import json, pathlib, sys, xml.etree.ElementTree as ET
out = pathlib.Path(sys.argv[1])
for path in sorted((out / 'tests').glob('TEST-*.xml')):
    test = ET.parse(path).getroot()
    assert all(int(test.get(k)) == 0 for k in ('skipped', 'errors', 'failures')), test.attrib
    print(test.get('name'), test.get('tests'))
for mode in ('codable','scenario'):
    values = json.loads((out / mode / 'results.json').read_text())
    assert all(item['passed'] for item in values)
    print(mode, len(values))
session = json.loads((out / 'sessions/results.json').read_text())
assert all(item['passed'] for item in session['results'])
assert len(session['results']) == 109 and session['frames'] == 598 and session['actions'] == 489
print('Sessions', len(session['results']), 'frames', session['frames'], 'actions', session['actions'])
for key in ('replayChecks', 'nativeReplayChecks', 'kotlinJournalChecks', 'sourceImportChecks'):
    assert session[key] == 488, (key, session[key])
    print(key, session[key])
PY
