#!/usr/bin/env python3
"""Exchange only synthetic test backups. Always boot a new, disposable Apple simulator."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/validation/3.3.0/season-handoff"
DD = ROOT / "output/validation/3.3.0/kmp-live/unit/DerivedData"
PRODUCTS = DD / "Build/Products"
DEVICES = {"phone": "iPhone-17-Pro", "pad": "iPad-Pro-11-inch-M5-12GB"}
FILES = ["apple-original.bmbackup", "apple-return.bmbackup", "apple-device.bmandroid", "native-device.bmandroid"]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--receive", type=Path, help="Directory produced by SeasonBackupExchangeTest")
    parser.add_argument("--android-device", type=Path, help="Optional SeasonBackupFlowTest output")
    parser.add_argument("--roundtrip", type=Path, help="Optional Android re-export after the first Apple return")
    parser.add_argument("--model", choices=DEVICES, default="phone")
    parser.add_argument("--built", action="store_true", help="Use the last Debug build-for-testing")
    args = parser.parse_args()
    if (args.roundtrip or args.android_device) and not args.receive:
        parser.error("--roundtrip and --android-device require --receive")
    run = OUT / (args.model + ("-receive-" if args.receive else "-send-") + uuid4().hex[:8])
    run.mkdir(parents=True)
    print(run, flush=True)
    if not args.built:
        with (run / "build.log").open("w") as f:
            subprocess.run(["xcodebuild", "-project", "BaseballMaster.xcodeproj", "-scheme", "BaseballMaster",
                            "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator", "-jobs", "3",
                            "-derivedDataPath", DD, "COMPILER_INDEX_STORE_ENABLE=NO", "-only-testing:BaseballMasterTests",
                            "build-for-testing"], cwd=ROOT, check=True, stdout=f, stderr=subprocess.STDOUT)
    manifest, = PRODUCTS.glob("BaseballMaster_iphonesimulator*.xctestrun")
    app = PRODUCTS / "Debug-iphonesimulator/BaseballMaster.app"
    device = subprocess.check_output(["xcrun", "simctl", "create", "BM-Season-" + run.name,
                                      "com.apple.CoreSimulator.SimDeviceType." + DEVICES[args.model],
                                      "com.apple.CoreSimulator.SimRuntime.iOS-26-2"], text=True).strip()
    try:
        def folder():
            data = subprocess.check_output(["xcrun", "simctl", "get_app_container", device,
                                            "com.jasonchen.baseballmaster", "data"], text=True).strip()
            return Path(data) / "Documents/SeasonHandoff"

        subprocess.run(["xcrun", "simctl", "bootstatus", device, "-b"], check=True, stdout=subprocess.DEVNULL)
        inputs = {}
        suite = "BaseballMasterTests/SeasonBackupTests"
        if args.receive:
            subprocess.run(["xcrun", "simctl", "install", device, app], check=True)
            incoming = folder() / "incoming"
            incoming.mkdir(parents=True)
            for name in FILES:
                src = args.receive / name
                inputs[name] = digest(src)
                shutil.copyfile(src, incoming / name)
            if args.android_device:
                for name in ("device.bmandroid", "device-return.bmbackup"):
                    src = args.android_device / name
                    inputs[name] = digest(src)
                    shutil.copyfile(src, incoming / name)
            if args.roundtrip:
                for name in ("apple-return-continued.bmbackup", "native-return-received.bmandroid"):
                    src = args.roundtrip / name
                    inputs[name] = digest(src)
                    shutil.copyfile(src, incoming / name)
            if inputs[FILES[0]] != digest(OUT / "apple.bmbackup"):
                raise RuntimeError("Returned original does not match the exported Apple file")
        with (run / "tests.log").open("w") as log:
            subprocess.run(["xcodebuild", "test-without-building", "-xctestrun", manifest, "-destination",
                            "platform=iOS Simulator,id=" + device, "-parallel-testing-enabled", "NO",
                            "-resultBundlePath", run / "Tests.xcresult", "-only-testing:" + suite],
                           cwd=ROOT, check=True, stdout=log, stderr=subprocess.STDOUT)
        log = (run / "tests.log").read_text(errors="replace")
        if "TEST EXECUTE SUCCEEDED" not in log or " skipped (" in log or "testReceiveReopenAndReturn]' passed" not in log:
            raise RuntimeError("Incomplete test run")
        for name, sha in inputs.items():
            if f"SEASON_READ {name} {sha} " not in log:
                raise RuntimeError("Missing read receipt for " + name)
        output = "native-return.bmbackup" if args.receive else "apple.bmbackup"
        copied = run / output
        shutil.copyfile(folder() / output, copied)
        if not args.receive and "SEASON_APPLE " + digest(copied) not in log:
            raise RuntimeError("Missing export receipt")
        if not args.roundtrip:  # Keep the exact file the Android side already received.
            shutil.copyfile(copied, OUT / output)
        result = dict(model=DEVICES[args.model], device=device, runtime="26.2", inputs=inputs,
                      outputs={output: digest(copied)}, application=digest(app / "BaseballMaster.debug.dylib"),
                      suite=suite, tests=[s.strip() for s in log.splitlines() if "Executed " in s][-1])
        print(result)
        (run / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], check=False)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True)


if __name__ == "__main__":
    main()
