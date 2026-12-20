#!/usr/bin/env python3
"""Run the regular iOS target against isolated local services and optional archived synthetic exchanges."""
import argparse
from contextlib import contextmanager
import hashlib
import os
from pathlib import Path
import runpy
import subprocess
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/validation/3.3.0/kmp-live/unit"
DERIVED = OUT / "DerivedData"
# These require a separate two-device driver, a production endpoint or a performance run.
EXCLUDE = [
    "testLargeSeasonAggregationAndBackupPerformance",
    "testV30ProductionHTTPSAppClientSyncArchiveAndClosedHistory",
    "testV320AndroidSamePlayHandoff", "testV314LiveScoringOnTwoSimulators",
]
FIXTURES = """
import {createLiveServer} from './live/server.mjs'
import {createCollaborationServer} from './collaboration/server.mjs'
import './collaboration/test/game-analysis-ui-fixture.mjs'
const current = createCollaborationServer({database: ':memory:', requestsPerMinute: 100000})
const legacy = createCollaborationServer({database: ':memory:', requestsPerMinute: 100000})
const live = createLiveServer({dbPath: ':memory:', createLimit: 500})
const [normal] = legacy.server.listeners('request')
legacy.server.removeAllListeners('request')
legacy.server.on('request', (req, res) => {
  if (req.url !== '/api/v3/capabilities') return normal(req, res)
  res.writeHead(200, {'Content-Type':'application/json'})
  res.end(JSON.stringify({protocol: 1, matchFormat: 2, capabilities: []}))
})
await Promise.all([[current, 18788], [legacy, 18789], [live, 18088]].map(
  ([app, port]) => new Promise(resolve => app.server.listen(port, '127.0.0.1', resolve))
))
console.log('ready')
"""


def run(command, log):
    with log.open("w") as stream:
        subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT, cwd=ROOT, check=True)


@contextmanager
def fixtures(dest):
    with (dest / "fixture.log").open("w") as stream:
        service = subprocess.Popen(["node", "--input-type=module", "-e", FIXTURES],
                                   stdout=subprocess.PIPE, stderr=stream, cwd=ROOT, text=True)
        try:
            if service.stdout.readline().strip() != "ready" or service.poll() is not None:
                raise RuntimeError(f"Could not start local fixtures. Check {stream.name}")
            yield
            if service.poll() is not None:
                raise RuntimeError("Local service terminated before tests completed")
        finally:
            service.terminate()
            service.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reuse-build", action="store_true", help="Use this run's build-for-testing products")
    parser.add_argument("--exchange", action="store_true", help="Include Build 37/38 and KMP G synthetic exchanges")
    parser.add_argument("--legacy-pitcher", type=Path, help="Also replay the synthetic pre-fix Swift pitcher backup")
    parser.add_argument("--continued-pitcher", type=Path, help="Verify the same backup after one more ball on Android")
    parser.add_argument("--runtime", default="26.2")
    args = parser.parse_args()
    if args.legacy_pitcher and not args.exchange:
        parser.error("--legacy-pitcher requires --exchange")
    if args.continued_pitcher and not args.legacy_pitcher:
        parser.error("--continued-pitcher requires --legacy-pitcher")
    os.environ.pop("BM_PRODUCTION_ACCEPTANCE", None)
    dest = OUT / ("regression-" + uuid4().hex[:8])
    dest.mkdir(parents=True)
    print(dest, flush=True)
    if not args.reuse_build:
        run(["xcodebuild", "-project", "BaseballMaster.xcodeproj", "-scheme", "BaseballMaster",
             "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator", "-jobs", "3",
             "-derivedDataPath", DERIVED, "COMPILER_INDEX_STORE_ENABLE=NO", "-only-testing:BaseballMasterTests",
             "build-for-testing"], dest / "build.log")
    test_run, = (DERIVED / "Build/Products").glob("BaseballMaster_iphonesimulator*.xctestrun")
    with fixtures(dest):
        device = subprocess.check_output([
            "xcrun", "simctl", "create", "BM-Live-" + dest.name, "com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro",
            "com.apple.CoreSimulator.SimRuntime.iOS-" + args.runtime.replace(".", "-")], text=True).strip()
        try:
            run(["xcrun", "simctl", "bootstatus", device, "-b"], dest / "boot.log")
            markers = []
            if args.exchange:
                # Reuse the same checked Build 38 and G inputs without substituting a lab app.
                source = runpy.run_path(str(Path(__file__).with_name("kmp-apple-exchange.py")))
                source["inject"](device, "phone", dest, derived=DERIVED)
                for path, name, label in [(args.legacy_pitcher, "legacy-pitcher", "LEGACY"),
                                          (args.continued_pitcher, "legacy-pitcher-continued", "CONTINUED")]:
                    if path:
                        data = path.read_bytes()
                        (source["app_documents"](device) / f"Cross38/{name}.bmbackup").write_bytes(data)
                        markers.append(f"BM330_{label}_PITCHER " + hashlib.sha256(data).hexdigest())
            run(["xcodebuild", "test-without-building", "-xctestrun", test_run, "-destination",
                 "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO", "-resultBundlePath",
                 dest / "Tests.xcresult", "-only-testing:BaseballMasterTests",
                 *["-skip-testing:BaseballMasterTests/GameStoreTests/" + case for case in EXCLUDE]], dest / "tests.log")
            log = (dest / "tests.log").read_text(errors="replace")
            if any(marker not in log for marker in markers):
                raise RuntimeError("A pitcher exchange backup was not verified")
            if "TEST EXECUTE SUCCEEDED" not in log or (args.exchange and " skipped (" in log):
                raise RuntimeError(f"Check {dest / 'tests.log'} for unexpected skips")
            print([line.strip() for line in log.splitlines() if "Executed " in line][-1])
        finally:
            subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
            subprocess.run(["xcrun", "simctl", "delete", device], check=True)


if __name__ == "__main__":
    main()
