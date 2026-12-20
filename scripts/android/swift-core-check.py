#!/usr/bin/env python3
"""Replay backups with original Swift GameStore/HistoryCorrection on macOS/Linux.

Uses the prior Swift rule reference for desktop parity. No Xcode, Core Data, UI, networking or
real-device result is implied. Inputs must be local modern-journal backups.
Run AFTER Kotlin/Room sample producers, never concurrently with them.
"""
import argparse
import base64
import hashlib
import json
import os
import platform
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[2]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--output', required=True, type=Path)
p.add_argument('--input-directory', type=Path)
p.add_argument('--scenario-directory', type=Path)
p.add_argument('--compile-only', action='store_true')
p.add_argument('--wire-main', action='store_true', help='Compile the independent Codable round-trip driver.')
p.add_argument('--reference-build', type=Path, help='Reuse this run’s compiled host after checking every source hash.')
a = p.parse_args()
assert (not a.input_directory and not a.scenario_directory) if a.compile_only else bool(a.input_directory) != bool(a.scenario_directory), 'Choose compile-only, backups or command scenarios'
if a.wire_main and not a.compile_only:
    p.error('--wire-main is only for the model compilation invoked by swift-wire-check.py')
out = a.output.resolve()
out.mkdir(parents=True, exist_ok=False)
cache = out / 'sources'
cache.mkdir()
metadata = []


def extract(path, slices=None, imports=()):
    raw = (ROOT / path).read_text()
    parts = []
    for start, end in slices or [(None, None)]:
        text = raw
        if start:
            assert text.count(start) == 1, (path, start)
            text = text[text.index(start):]
        if end:
            assert text.count(end) == 1, (path, end)
            text = text[:text.index(end)]
        parts.append(text)
    text = 'import Foundation\n' + '\n'.join(parts)
    for module in imports:
        text = text.replace('import ' + module, '')
    target = cache / Path(path).name
    target.write_text(text)
    metadata.append(dict(path=path, sha256=hashlib.sha256(raw.encode()).hexdigest(),
                         slices=slices, removedImports=imports,
                         extractedSha256=hashlib.sha256(target.read_bytes()).hexdigest()))
    return target


sources = [
    extract('BaseballMaster/Models.swift'),
    extract('BaseballMaster/GameStore.swift', imports=('Combine',)),
    extract('BaseballMaster/HistoryCorrection.swift', imports=('CryptoKit',)),
    extract('BaseballMaster/Statistics.swift'),
    extract('BaseballMaster/PersistenceController.swift', [('struct RosterSnapshot:', '@MainActor')]),
    extract('BaseballMaster/LocalBackup.swift', [(None, 'struct TeamArchiveManifest:')], ('CryptoKit',)),
    extract('BaseballMaster/BattedBall.swift', [(None, 'struct RecordingMethodPicker:'),
        ('struct BatterContact:', 'struct BatterPerformanceSheet:')], ('SwiftUI',)),
    extract('BaseballMaster/SituationRecording.swift', [(None, 'enum SituationFieldMode:'),
        ('@MainActor\nextension GameStore {\n    func situationNeedsTimingDecision', 'struct SituationExistingPlay'),
        ('@MainActor\nextension GameStore {\n    /// A practice correction', None),
        ('func situationDefensivePlay(', '@MainActor\nextension GameStore {\n    func situationNeedsTimingDecision')], ('SwiftUI',)),
    extract('BaseballMaster/SharedMatches.swift', [(None, 'protocol MatchService {'),
        ('struct MatchPlayerLink:', 'struct HistoricalImportCandidate:')], ('Combine', 'CryptoKit')),
    extract('BaseballMaster/Components.swift', [('func statText(_ value: Double)', 'struct WorkbenchLineScore:')], ('SwiftUI',)),
    # Current stored games include DH, schedule, responsibility and return-lineage types.
    # Keep each slice anchored before UI or network code. Do not approximate the wire types.
    *[extract(f'BaseballMaster/{name}.swift') for name in (
        'PlayRuling', 'PitchRuling', 'BattingRuling', 'EarnedRunReconstruction',
        'BulkRosterImport', 'PlayAction', 'StartingLineup', 'BackupGameVersion', 'BackupIdentity')],
    extract('BaseballMaster/TeamSchedule.swift', [('struct TeamScheduleNotice:', 'private struct ScheduleFeed:')]),
    extract('BaseballMaster/ScheduleScoring.swift', [
        (None, 'extension GameStore {\n    func scheduleKey('),
        ('extension GameState {', 'struct ScheduleSyncResult')]),
    extract('BaseballMaster/BackupMerge.swift', [(None, 'extension GameStore {')]),
    extract('BaseballMaster/AndroidGameReplay.swift', imports=('CryptoKit',)),
    extract('BaseballMaster/AndroidSourceReturn.swift'),
    extract('BaseballMaster/AndroidBackupReader.swift'),
]
canonical = extract('BaseballMasterTests/GameStoreTests.swift', [('    func canonical() throws -> [String: Any] {', '    func step(_ command:')])
canonical.write_text('import Foundation\n@MainActor final class OriginalCanonical {\nlet store: GameStore\ninit(_ store: GameStore) {self.store=store}\n' + canonical.read_text().removeprefix('import Foundation\n') + '\n}\n')
metadata[-1]['wrapper'] = 'OriginalCanonical: store property and initializer only'
metadata[-1]['extractedSha256'] = hashlib.sha256(canonical.read_bytes()).hexdigest()
sources.append(canonical)
drivers = ['swift-core/LinuxAdapters.swift', 'swift-core/ReferenceScoring.swift']
drivers += ['swift-wire/main.swift'] if a.wire_main else [
    'swift-core/HarnessMain.swift', 'swift-core/ScenarioHarness.swift', 'swift-core/InteractiveHarness.swift']
for name in drivers:
    source = ROOT / 'scripts/android' / name
    target = cache / source.name
    target.write_bytes(source.read_bytes())
    metadata.append(dict(path=str(source.relative_to(ROOT)), sha256=hashlib.sha256(source.read_bytes()).hexdigest()))
    sources.append(target)
# SHA-256 uses CryptoKit on macOS and OpenSSL on Linux, with a known-answer
# check in the driver. No mock hashes.
if platform.system() != 'Darwin':
    header = Path('/usr/include/openssl/sha.h')
    assert header.exists(), 'Install OpenSSL development headers; no reference check ran'
    (cache / 'module.modulemap').write_text('module COpenSSL [system] { header "' + str(header) + '" link "crypto" export * }\n')
# macOS uses the real system CryptoKit implementation in the adapter. Neither
# platform needs modified application source or a substituted hash function.
compiler = os.environ.get('SWIFTC', shutil.which('swiftc'))
assert compiler, 'Set SWIFTC to an installed Swift compiler'
(out / 'sources.json').write_text(json.dumps(metadata, indent=2))
(out / 'swift-version.txt').write_text(subprocess.check_output([compiler, '--version'], text=True))
if a.reference_build:
    reference = a.reference_build.resolve()
    binary = reference / 'swift-core'
    receipt = json.loads((reference / 'binary.json').read_text())
    for name in ('sources.json', 'swift-version.txt'):
        if (reference / name).read_bytes() != (out / name).read_bytes():
            raise SystemExit('Reference inputs changed, recompile Swift before checking the next set.')
    if receipt['sha256'] != hashlib.sha256(binary.read_bytes()).hexdigest():
        raise SystemExit('The Swift binary differs from the build receipt.')
else:
    binary = out / 'swift-core'
    main = [] if a.wire_main else ['-parse-as-library']
    command = [compiler, '-swift-version', '5', *main, '-I', str(cache), *map(str, sources), '-o', str(binary)]
    with (out / 'compile.log').open('w') as log:
        subprocess.run(command, check=True, stdout=log, stderr=subprocess.STDOUT)
(out / 'binary.json').write_text(json.dumps(dict(binary=str(binary), sha256=hashlib.sha256(binary.read_bytes()).hexdigest()), indent=2))
if a.compile_only:
    print(json.dumps(dict(compiled=True, binary=str(binary), testsRun=False)))
    raise SystemExit(0)
if a.scenario_directory:
    inputs = sorted(a.scenario_directory.resolve().glob('*.scenario.json'))
    assert inputs, 'No scenarios; no check ran'
    results = []
    # executeHistoryCommand starts a NEW transaction. The current Swift
    # captureHistoryOperation writes version 1 even when this fixture came
    # from before earned-run reconstruction. Keep both expectations.
    versioned = json.loads((ROOT / 'scripts/android/swift-core/earned-v1.json').read_bytes())
    applied = []
    for index, path in enumerate(inputs):
        source = path.read_bytes()
        scenario = json.loads(source)
        fixture_path = (ROOT / 'contracts/fixtures/android-parity' / scenario['sourceFixture']).resolve()
        assert fixture_path.is_relative_to(ROOT / 'contracts/fixtures/android-parity')
        fixture_bytes = fixture_path.read_bytes()
        assert hashlib.sha256(fixture_bytes).hexdigest() == scenario['sourceFixtureSHA256'], 'Frozen fixture changed'
        fixture = json.loads(fixture_bytes)
        assert scenario['stored'] == fixture['iosInitialPayload'], 'Initial iOS payload changed'
        assert [s['expected'] for s in scenario['steps']] == [s['expected'] for s in fixture['steps']], 'Frozen expectations changed'
        changes = [row for row in versioned if row['fixture'] == scenario['sourceFixture']]
        for row in changes:
            target = scenario['steps'][row['step']]['expected']
            for key in row['path'][:-1]:
                target = target[key]
            field = row['path'][-1]
            if target[field] != row['legacy']:
                raise ValueError(f"Legacy expectation changed: {row}")
            target[field] = row['v1']
            applied.append(row)
        copied = out / f'{index:03}-{path.stem}.input.json'
        if changes:
            (out / f'{index:03}-{path.stem}.legacy.json').write_bytes(source)
        copied.write_bytes(json.dumps(scenario, separators=(',', ':')).encode() if changes else source)
        report = out / f'{index:03}-{path.stem}.report.json'
        run = subprocess.run([str(binary), '--scenario', str(copied), str(report)], capture_output=True, text=True)
        result = json.loads(report.read_bytes()) if run.returncode == 0 else {}
        for row in changes:
            step = result['steps'][row['step']]
            journal = step['storedGame']['state']['historyJournal']
            if journal['operations'][-1].get('earnedRunVersion') != 1:
                raise ValueError('Cannot use current expectations for a legacy journal')
        results.append(dict(input=str(path), sourceSha256=hashlib.sha256(source).hexdigest(),
                            passed=result.get('passed', False), exitCode=run.returncode,
                            report=report.name, stdout=run.stdout, stderr=run.stderr))
    (out / 'earned-v1-applied.json').write_text(json.dumps(applied, indent=2))
    (out / 'results.json').write_text(json.dumps(results, indent=2))
    print(json.dumps(dict(scenarios=len(results), passed=sum(r['passed'] for r in results))))
    if not all(r['passed'] for r in results):
        raise SystemExit('Swift command execution mismatch; see reports (not an iOS App result)')
    raise SystemExit(0)
inputs = sorted(a.input_directory.resolve().glob('*.bmbackup'))
assert inputs, 'No backups; no check ran'
results = []
checks = ('scoreMatches', 'operationIDsPreserved', 'sourceEventIDsPreserved',
          'sourceAppearanceIDsPreserved', 'eventsEqualWithinOneMillisecond', 'logsEqualWithinOneMillisecond', 'appearancesEqual',
          'journalEqual', 'checkpointPreserved')
for index, path in enumerate(inputs):
    source = path.read_bytes()
    envelope = json.loads(source)
    payload = base64.b64decode(envelope['payload'], validate=True)
    assert hashlib.sha256(payload).hexdigest() == envelope['checksum'], path
    name = f'{index:03}-{path.stem}'
    raw = out / f'{name}.snapshot.json'
    raw.write_bytes(payload)
    replay = out / f'{name}.swift.json'
    report = out / f'{name}.report.json'
    run = subprocess.run([str(binary), str(raw), str(replay), str(report)], capture_output=True, text=True)
    rows = json.loads(report.read_bytes()) if run.returncode == 0 else []
    passed = bool(rows) and all(row.get(key) is True for row in rows for key in checks)
    result = dict(input=str(path), sourceSha256=hashlib.sha256(source).hexdigest(),
                  passed=passed, exitCode=run.returncode, games=rows, stdout=run.stdout, stderr=run.stderr)
    if passed:
        encoded = replay.read_bytes()
        outer = dict(envelope, payload=base64.b64encode(encoded).decode(), checksum=hashlib.sha256(encoded).hexdigest())
        (out / f'{name}.bmbackup').write_text(json.dumps(outer, separators=(',', ':')))
    results.append(result)
(out / 'results.json').write_text(json.dumps(results, indent=2))
print(json.dumps(dict(files=len(results), passed=sum(r['passed'] for r in results))))
if not all(r['passed'] for r in results):
    raise SystemExit('Swift reference mismatch; see results.json (not an iOS App result)')
