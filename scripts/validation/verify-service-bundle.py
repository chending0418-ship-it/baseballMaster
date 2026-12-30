#!/usr/bin/env python3
"""Build or check an offline service candidate from committed Git objects. No network or runtime data."""
import argparse
import hashlib
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WATCH = ('index.html', 'watch.js', 'style.css', 'app-icon.png')
ADMIN = ('app.js', 'index.html', 'style.css', 'launch.js', 'app-icon.png', 'launch-identity.png',
         'launch-background.png', 'drill-buddy-launch-background.svg', 'drill-buddy-launch-identity.png',
         'drill-buddy-launch-identity-reverse.png')
LIVE = ('index.html', 'app.js', 'style.css', 'app-icon.png', 'overlay.html', 'overlay.js', 'overlay.css')
GATEWAY = ('collaboration/deploy/nginx-v3.conf', 'live/deploy/nginx-obs-overlay.conf')


def git(repo, *args):
    return subprocess.check_output(['git', '-C', str(repo), *args])


def sha(data):
    return hashlib.sha256(data).hexdigest()


ROLLBACK_LOCK = ROOT / 'collaboration/deploy/rollback-2026-12-30.json'


def sources(website, pins=None):
    # Pin both heads before reading any blobs. An untracked local asset cannot sneak into a release.
    app = pins['servicesCommit'] if pins else git(ROOT, 'rev-parse', 'HEAD').decode().strip()
    site = pins['websiteCommit'] if pins else git(website, 'rev-parse', 'HEAD').decode().strip()
    modules = git(ROOT, 'ls-tree', '--name-only', app + ':collaboration').decode().splitlines()
    modules = [f for f in modules if f.endswith('.mjs') or f == 'package.json']
    if not {'server.mjs', 'games.mjs', 'broadcasts.mjs', 'maintenance.mjs', 'launch-screen.mjs'} <= set(modules):
        raise ValueError('Incomplete collaboration source tree')
    paths = ['collaboration/' + f for f in modules] + ['collaboration/admin/public/' + f for f in ADMIN]
    files = {'team/' + f: git(ROOT, 'show', app + ':' + f) for f in paths}
    for f in ['live/server.mjs', 'live/package.json'] + ['live/public/' + name for name in LIVE]:
        files[f] = git(ROOT, 'show', app + ':' + f)
    files['team/live/server.mjs'] = files['live/server.mjs']
    for name in WATCH:
        path = 'website/public/watch/' + name
        files['team/' + path] = git(website, 'show', site + ':' + path)
    # The OBS gateway serves these three static files outside the live process.
    overlays = {'overlays/' + f: sha(files['live/public/' + f]) for f in LIVE if f.startswith('overlay.')}
    manifest = {
        'servicesCommit': app, 'websiteCommit': site,
        'files': {name: sha(data) for name, data in sorted(files.items())},
        'gatewayTemplates': {f: sha(git(ROOT, 'show', app + ':' + f)) for f in GATEWAY},
        'externalOverlayAssets': overlays,
    }
    return files, manifest


def verify(folder, expected):
    if not folder.is_dir() or folder.is_symlink():
        raise ValueError('Expected a local service bundle directory')
    paths = list(folder.rglob('*'))
    bad = [str(p.relative_to(folder)) for p in paths if p.is_symlink() or not (p.is_file() or p.is_dir())]
    if bad:
        raise ValueError('Unexpected links or special files: ' + ', '.join(bad))
    actual = {p.relative_to(folder).as_posix() for p in paths if p.is_file()}
    errors = ['unexpected ' + rel for rel in sorted(actual - expected.keys())]
    for rel, digest in expected.items():
        if rel not in actual:
            errors.append('missing ' + rel)
        elif sha((folder / rel).read_bytes()) != digest:
            errors.append('changed ' + rel)
    if errors:
        raise ValueError('Bundle mismatch: ' + ', '.join(errors))


def compare_receipt(expected, receipt):
    # Accept either a raw release manifest or the local, redacted production audit.
    observed = {}
    for path, row in receipt['files'].items():
        if path.startswith(('live/', 'team/', 'website/')):
            observed[path] = row.get('production') if isinstance(row, dict) else row
    for path, apk in receipt.get('apk', {}).items():
        if (path.startswith('website/assets/android/') and path.endswith('.apk')
                and apk.get('sameManifest') and apk.get('originHttps')):
            observed.setdefault(path, apk.get('hash'))
    for row in receipt.get('publicReads', []):
        path = row.get('target')
        if path in ('live/public/overlay.html', 'live/public/overlay.js', 'live/public/overlay.css'):
            if str(row.get('status')) == '200':
                observed.setdefault(path, row.get('sha'))
    differences = {}
    for path, value in expected.items():
        if observed.get(path) != value:
            differences[path] = {'expected': value, 'observed': observed.get(path)}
    other = sorted(observed.keys() - expected.keys())
    # Documents, previous URL aliases and isolated test fixtures may exist in a historical receipt.
    unexpected = [p for p in other if p not in ('website/coach-pocket.html', 'website/coach-pocket-support.html')
                  and not p.startswith(('team/collaboration/test/', 'team/collaboration/deploy/', 'live/deploy/'))
                  and not p.endswith('.md')]
    return {'matches': len(expected) - len(differences), 'differentOrMissing': differences,
            'unexpected': unexpected, 'outsideRuntime': sorted(set(other) - set(unexpected))}


def website_hashes(website, commit):
    paths = git(website, 'ls-tree', '-rz', '--name-only', commit, 'website/public').decode().strip('\0').split('\0')
    result = {}
    for path in paths:
        if not path.startswith('website/public/'):
            raise ValueError('Missing website/public at the selected commit')
        name = 'website/' + path.removeprefix('website/public/')
        content = git(website, 'show', commit + ':' + path)
        result[name] = sha(content)
        if name.startswith('website/assets/android/') and name.endswith('/SHA256SUMS.txt'):
            digest, apk = content.decode().strip().split()
            if len(digest) != 64 or Path(apk).name != apk or not apk.endswith('.apk'):
                raise ValueError('Invalid Android manifest: ' + path)
            result[name.removesuffix('SHA256SUMS.txt') + apk] = digest
    return result


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--website', type=Path, required=True, help='Website Git worktree (committed HEAD)')
    action = cli.add_mutually_exclusive_group(required=True)
    action.add_argument('--prepare', type=Path, help='Create a new, previously absent, local review directory')
    action.add_argument('--check', type=Path, help='Verify a previously assembled local candidate, read-only')
    action.add_argument('--audit', type=Path, help='Compare an offline code manifest to both committed HEADs')
    action.add_argument('--prepare-rollback', type=Path, help='Rebuild the separately reviewed, pinned fallback')
    action.add_argument('--check-rollback', type=Path, help='Verify the actual fallback, not a current branch or user-supplied manifest')
    args = cli.parse_args()
    pins = None
    if args.check_rollback or args.prepare_rollback:
        pins = json.loads(ROLLBACK_LOCK.read_text())
        if args.check_rollback:
            # The reviewed bytes can still be checked after branch cleanup.
            verify(args.check_rollback, pins['files'])
            print(json.dumps(pins, indent=2, sort_keys=True))
            return
        args.prepare = args.prepare_rollback
    files, manifest = sources(args.website, pins)
    if pins and manifest != pins:
        raise ValueError('Rollback baseline differs from the reviewed service lock')
    if args.audit:
        receipt = json.loads(args.audit.read_text())
        if not isinstance(receipt, dict) or not isinstance(receipt.get('files'), dict):
            raise ValueError('Expected a JSON object with files keyed by role and relative path')
        expected = {**manifest['files'], **website_hashes(args.website, manifest['websiteCommit'])}
        audit = compare_receipt(expected, receipt)
        print(json.dumps({'servicesCommit': manifest['servicesCommit'], 'websiteCommit': manifest['websiteCommit'],
                          'compared': len(expected), **audit}, ensure_ascii=False, indent=2))
        if audit['differentOrMissing'] or audit['unexpected']:
            sys.exit(1)
        return
    if args.prepare:
        args.prepare.mkdir(mode=0o700, exist_ok=False)
        for rel, data in files.items():
            target = args.prepare / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            with target.open('xb') as stream:
                stream.write(data)
    verify(args.prepare or args.check, manifest['files'])
    print(json.dumps(manifest, indent=2, sort_keys=True))


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        sys.exit(str(exc))
