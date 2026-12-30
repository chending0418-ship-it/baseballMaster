"""Run from the service repo with Python's unittest discovery."""
import importlib.util
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

spec = importlib.util.spec_from_file_location('bundle', Path(__file__).with_name('verify-service-bundle.py'))
bundle = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bundle)


class BundleTest(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.files = ['live/server.mjs', 'team/live/server.mjs', 'team/collaboration/broadcasts.mjs',
                      'team/collaboration/games.mjs', 'team/website/public/watch/index.html']
        self.expected = {name: bundle.sha(b'candidate') for name in self.files}
        for name in self.files:
            p = self.root / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(b'candidate')

    def test_rejects_old_maintenance_even_if_other_runtime_files_match(self):
        import json
        pins = json.loads(bundle.ROLLBACK_LOCK.read_text())
        name = 'team/collaboration/maintenance.mjs'
        old = 'b705da2a5d2a12d1e6388d73971e334128bef37a2e35ef1cb24956613bcf127e'
        self.assertNotEqual(pins['files'][name], old)
        self.assertEqual(pins['files']['live/server.mjs'], pins['files']['team/live/server.mjs'])
        (self.root / name).write_bytes(b'old maintenance')
        with self.assertRaisesRegex(ValueError, 'changed ' + name):
            bundle.verify(self.root, {**self.expected, name:pins['files'][name]})

    def test_detects_stale_copies_and_callers_even_if_both_copies_are_old(self):
        bundle.verify(self.root, self.expected)
        for path in self.files:
            with self.subTest(file=path):
                p = self.root / path
                p.write_bytes(b'old')
                with self.assertRaisesRegex(ValueError, 'changed ' + path):
                    bundle.verify(self.root, self.expected)
                p.write_bytes(b'candidate')
        for path in self.files[:2]:
            (self.root / path).write_bytes(b'old')
        with self.assertRaisesRegex(ValueError, 'changed live/server'):
            bundle.verify(self.root, self.expected)

    def test_receipt_rejects_old_helper_missing_download_and_unexpected_runtime(self):
        apk = 'website/assets/android/example.apk'
        obs = 'live/public/overlay.html'
        required = {**self.expected, apk:'apk-hash', obs:'obs-hash'}
        receipt = {'files': {**self.expected, apk:'apk-hash'},
                   'publicReads': [{'target':obs, 'status':'200', 'sha':'obs-hash'}]}
        self.assertEqual(bundle.compare_receipt(required, receipt)['matches'], len(required))
        del receipt['files'][apk]
        receipt['apk'] = {apk: {'sameManifest':True, 'originHttps':True, 'hash':'apk-hash'}}
        self.assertEqual(bundle.compare_receipt(required, receipt)['matches'], len(required))
        receipt['apk'][apk]['originHttps'] = False
        receipt['files'][self.files[1]] = {'production':'stale'}
        receipt['files']['team/old.mjs'] = 'old'
        receipt['files']['website/coach-pocket.html'] = 'redirect'
        receipt['publicReads'][0]['status'] = '404'
        result = bundle.compare_receipt(required, receipt)
        self.assertEqual(set(result['differentOrMissing']), {self.files[1], apk, obs})
        self.assertEqual(result['unexpected'], ['team/old.mjs'])
        self.assertEqual(result['outsideRuntime'], ['website/coach-pocket.html'])

    def test_missing_unlisted_and_symlink(self):
        p = self.root / self.files[1]
        p.unlink()
        with self.assertRaisesRegex(ValueError, 'missing'):
            bundle.verify(self.root, self.expected)
        p.symlink_to(self.root / self.files[0])
        with self.assertRaisesRegex(ValueError, 'links'):
            bundle.verify(self.root, self.expected)
        p.unlink()
        p.write_bytes(b'candidate')
        (self.root / 'untracked.sqlite').touch()
        with self.assertRaisesRegex(ValueError, 'unexpected'):
            bundle.verify(self.root, self.expected)


if __name__ == '__main__':
    unittest.main()
