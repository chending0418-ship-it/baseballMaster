"""Package the checked, original iOS 3.3.0 simulator screenshots, text and synthetic review sample."""
from pathlib import Path
import hashlib
import json
import plistlib
import shutil
import struct
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
DOCS = ROOT / "ios/docs/releases/3.3.0"
OUT = ROOT / "output/releases/3.3.0"
UI = ROOT / "output/validation/3.3.0/season-handoff"
SCENES = {"loaded": "01-live-scoring", "tournament": "02-tournament", "cup": "03-opponent",
          "player": "04-player", "home-list": "05-matches", "pdf": "06-report"}


def sha(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def require(ok, detail):
    if not ok:
        raise ValueError(detail)


def package(stage):
    fields = {"keywords-zh-Hans": 100, "promotional-text-zh-Hans": 170, "whats-new-zh-Hans": 4000,
              "description-zh-Hans": 4000, "review-notes-zh-Hans": 4000, "review-notes-en": 4000}
    for key, limit in fields.items():
        source = DOCS / (key + ".txt")
        text = source.read_text().strip()
        size = len(text.encode()) if key.startswith("keywords") else len(text)
        require(0 < size <= limit, key)
        shutil.copyfile(source, stage / source.name)
    for name in ("APPSTORE-填写清单.md", "PRIVACY-REVIEW.md", "Build1-归档与分发.md", "截图索引.md"):
        shutil.copyfile(DOCS / name, stage / name)
    sample = UI / "apple.bmbackup"
    # Only the exact, reviewed synthetic SeasonBackupTests fixture may be attached.
    require(sha(sample) == "189c67326428f3988cb5931a1558b9a068e394847af2c02d67e0ff02bea22f4a", "Unexpected demo")
    with zipfile.ZipFile(stage / "ReviewDemo.zip", "w", zipfile.ZIP_DEFLATED) as demo:
        demo.write(sample, "WinterCup.bmbackup")
    fingerprints = set()
    for device, folder, size in (("iphone", "iPhone-6.9", (1320, 2868)), ("ipad", "iPad-13", (2064, 2752))):
        stats = UI / "ui" if device == "iphone" else OUT / "proof/stats"
        log = json.loads((stats / (device + ".json")).read_text())
        dest = stage / "screenshots" / folder
        dest.mkdir(parents=True)
        for name, label in SCENES.items():
            if name == "loaded":
                png = OUT / "proof/desk/screens" / (device[1:] + "-loaded.png")
            else:
                png = stats / "screens" / f"{device}-{name}.png"
                require(sha(png) == log["screens"][name]["sha256"], png)
            data = png.read_bytes()
            require(data.startswith(b"\x89PNG\r\n\x1a\n") and struct.unpack(">II", data[16:24]) == size, png)
            require(data[24:26] == bytes([8, 2]) and b"tRNS" not in data, png)
            fingerprints.add(sha(png))
            shutil.copyfile(png, dest / (label + ".png"))
    require(len(fingerprints) == 12, "Duplicate image")
    files = sorted(f for f in stage.rglob("*") if f.is_file())
    (stage / "SHA256SUMS.txt").write_text("".join(f"{sha(f)}  {f.relative_to(stage)}\n" for f in files))


if __name__ == "__main__":
    app = OUT / "build1/BaseballMaster-3.3.0-build1.xcarchive/Products/Applications/BaseballMaster.app"
    info = plistlib.loads((app / "Info.plist").read_bytes())
    require((info["CFBundleShortVersionString"], info["CFBundleVersion"]) == ("3.3.0", "1"), "Archive")
    require(sha(app / "BaseballMaster") in (DOCS / "Build1-归档与分发.md").read_text(), "Wrong binary")
    archive = OUT / "BaseballMaster-3.3.0-AppStore.zip"
    require(not archive.exists() and not (OUT / "AppStore").exists(), "Existing delivery, choose a clean directory")
    with tempfile.TemporaryDirectory(dir=OUT) as t:
        stage = Path(t) / "AppStore"
        stage.mkdir()
        package(stage)
        zipped = Path(t) / archive.name
        with zipfile.ZipFile(zipped, "w", zipfile.ZIP_DEFLATED) as bundle:
            for f in sorted(stage.rglob("*")):
                if f.is_file():
                    bundle.write(f, f.relative_to(stage))
        with zipfile.ZipFile(zipped) as bundle:
            require(bundle.testzip() is None, "Damaged zip")
            for f in bundle.namelist():
                require(bundle.read(f) == (stage / f).read_bytes(), f)
        stage.rename(OUT / "AppStore")
        zipped.rename(archive)
    print(sha(archive), archive.name)
