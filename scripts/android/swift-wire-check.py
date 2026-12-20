#!/usr/bin/env python3
"""Compile original Swift Codable models for a non-UI, non-GameStore wire check.

SWIFTC must name an installed Swift compiler. Sources are copied to output/cache;
application files are never edited. No Xcode/iOS runtime result is implied.
"""
import argparse
import base64
import hashlib
import json
import sys
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--output', required=True, type=Path)
p.add_argument('--input', action='append', type=Path, dest='inputs')
p.add_argument('--input-directory', type=Path)
p.add_argument('--reference-build', type=Path, help='Prior build with identical source, Swift and binary digests')
a = p.parse_args()
a.output = a.output.resolve()
# The current Codable types depend on the same schedule, DH, correction and
# backup types as the Swift replay host. Keep one hash-checked extraction
# while retaining the standalone model driver and its negative cases.
command = [sys.executable, str(ROOT / 'scripts/android/swift-core-check.py'),
           '--compile-only', '--wire-main', '--output', str(a.output)]
if a.reference_build:
    command.extend(['--reference-build', str(a.reference_build)])
subprocess.run(command, check=True)
binary = Path(json.loads((a.output / 'binary.json').read_text())['binary'])
assert not (a.inputs and a.input_directory), 'Use --input or --input-directory'
inputs = a.inputs or sorted((a.input_directory or ROOT / 'contracts/fixtures/android-parity/backup').glob('*.bmbackup'))
assert inputs, 'No backup inputs; no check was performed'
results = []
for index, input_path in enumerate(inputs):
    input_path = input_path.resolve()
    # Hash exactly the bytes passed to Swift, even if a producer regenerates the
    # path during this run. The return-leg check will reject a changed input.
    source_bytes = input_path.read_bytes()
    envelope = json.loads(source_bytes)
    payload = base64.b64decode(envelope['payload'], validate=True)
    assert hashlib.sha256(payload).hexdigest() == envelope['checksum'], input_path
    name = f'{index:03}-{input_path.stem}'
    raw_input = a.output / f'{name}.snapshot.json'
    raw_output = a.output / f'{name}.swift.json'
    raw_input.write_bytes(payload)
    run = subprocess.run([str(binary), str(raw_input), str(raw_output)], capture_output=True, text=True)
    result = {'input': str(input_path), 'passed': run.returncode == 0, 'stdout': run.stdout, 'stderr': run.stderr,
              'sourceSha256': hashlib.sha256(source_bytes).hexdigest()}
    if run.returncode == 0:
        encoded = raw_output.read_bytes()
        outer = dict(envelope, payload=base64.b64encode(encoded).decode(), checksum=hashlib.sha256(encoded).hexdigest())
        (a.output / f'{name}.bmbackup').write_text(json.dumps(outer, separators=(',', ':')))
    if run.returncode == 0:
        invalid = json.loads(payload)
        del invalid['teams']
        invalid_path = a.output / f'{name}.invalid-missing-teams.json'
        invalid_path.write_text(json.dumps(invalid))
        rejected = subprocess.run([str(binary), str(invalid_path), str(a.output / f'{name}.invalid-output.json')], capture_output=True, text=True)
        result['negativeExitCode'] = rejected.returncode
        result['missingRequiredFieldRejected'] = rejected.returncode == 1 and not (a.output / f'{name}.invalid-output.json').exists()
        result['passed'] = result['passed'] and result['missingRequiredFieldRejected']
    results.append(result)
(a.output / 'results.json').write_text(json.dumps(results, indent=2))
print(json.dumps({'files': len(results), 'passed': sum(r['passed'] for r in results)}))
if not all(r['passed'] for r in results):
    raise SystemExit('Swift model decode failed; see results.json')
