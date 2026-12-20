"""Package archived Build 4, or prepare five-tab review materials without claiming a signed build."""
from pathlib import Path
import hashlib
import json
import plistlib
import shutil
import struct
import argparse
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
DOCS = ROOT / "ios/docs/releases/3.3.0"
RELEASE = ROOT / "output/releases/3.3.0"
OUT = RELEASE / "build4"
UI = ROOT / "output/validation/3.3.0/season-handoff"
ART = RELEASE / "proof/artwork-build4"
DEVICES = {"iPhone-6.3": (1206, 2622), "iPad-13": (2064, 2752), "iPhone-6.9": (1320, 2868)}
PLACEMENTS = {"标题": [(3840, 1646), (5244, 2950)],
              "搜索结果": [(3840, 2560), (1920, 1280), (5244, 2950)]}


def sha(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def require(ok, detail):
    if not ok:
        raise ValueError(detail)


def package(stage, tournament=False):
    fields = {"keywords-zh-Hans": 100, "promotional-text-zh-Hans": 170, "whats-new-zh-Hans": 4000,
              "description-zh-Hans": 4000, "review-notes-zh-Hans": 4000, "review-notes-en": 4000}
    for key, limit in fields.items():
        source = DOCS / (key + ".txt")
        text = source.read_text().strip()
        size = len(text.encode()) if key.startswith("keywords") else len(text)
        require(0 < size <= limit, key)
        shutil.copyfile(source, stage / source.name)
    guides = ["APPSTORE-填写清单.md", "PRIVACY-REVIEW.md", "截图索引.md"]
    if tournament:
        guides += ["name-zh-Hans.txt", "subtitle-zh-Hans.txt", "编辑推荐.txt"]
        for filename in guides[3:5]:
            require(0 < len((DOCS / filename).read_text().strip()) <= 30, filename)
    else:
        guides.append("Build4-归档与分发.md")
    for name in guides:
        shutil.copyfile(DOCS / name, stage / name)
    sample = UI / "apple.bmbackup"
    # Only the exact, reviewed synthetic SeasonBackupTests fixture may be attached.
    require(sha(sample) == "189c67326428f3988cb5931a1558b9a068e394847af2c02d67e0ff02bea22f4a", "Unexpected demo")
    with zipfile.ZipFile(stage / "ReviewDemo.zip", "w", zipfile.ZIP_DEFLATED) as demo:
        demo.write(sample, "WinterCup.bmbackup")
    manifest = json.loads((ART / "manifest.json").read_text())
    for name, expected in manifest["sources"].items():
        require(sha(ROOT / name) == expected, name)
    entries = {f["relative"]: f for f in manifest["files"]}
    require(len(entries) == 23 and len({f["sha256"] for f in entries.values()}) == 23, "Artwork count")
    def copy_image(file, size, editorial):
        relative = file.relative_to(ART)
        info = entries.pop(relative.as_posix())
        require(sha(file) == info["sha256"] and len(info["bounds"]) in (4, 6), file)
        require(bool(info.get("safe")) == editorial, file)
        data = file.read_bytes()
        require(data.startswith(b"\x89PNG\r\n\x1a\n") and struct.unpack(">II", data[16:24]) == size, file)
        require(data[24:26] == bytes([8, 2]) and b"iCCP" in data, file)
        require(info["sha256"] not in manifest["sources"].values(), "Unframed screenshot")
        (stage / relative).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(file, stage / relative)

    for device, size in DEVICES.items():
        images = sorted((ART / "screenshots" / device).glob("*.png"))
        require([p.name[:3] for p in images] == [f"{n:02}-" for n in range(1, 7)], device)
        for file in images:
            copy_image(file, size, False)
    for slot, sizes in PLACEMENTS.items():
        for w, h in sizes:
            prefix = "header" if slot == "标题" else "search"
            copy_image(ART / "creative" / slot / f"{prefix}-{w}x{h}.png", (w, h), True)
    require(not entries, "Unvalidated artwork")
    files = sorted(f for f in stage.rglob("*") if f.is_file())
    (stage / "SHA256SUMS.txt").write_text("".join(f"{sha(f)}  {f.relative_to(stage)}\n" for f in files))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--tournament", action="store_true", help="Prepare assets for five tabs, independent of the old Build 4 archive")
    tournament = parser.parse_args().tournament
    if tournament:
        DOCS = DOCS / "tournament"
        OUT = RELEASE / "tournament"
        ART = OUT / "proof/artwork"
        archive = OUT / "BaseballMaster-3.3.0-赛会版-AppStore.zip"
    else:
        app = OUT / "BaseballMaster-3.3.0-build4.xcarchive/Products/Applications/BaseballMaster.app"
        info = plistlib.loads((app / "Info.plist").read_bytes())
        require((info["CFBundleShortVersionString"], info["CFBundleVersion"]) == ("3.3.0", "4"), "Archive")
        require(sha(app / "BaseballMaster") in (DOCS / "Build4-归档与分发.md").read_text(), "Wrong binary")
        archive = OUT / "BaseballMaster-3.3.0-Build4-AppStore.zip"
    require(not archive.exists() and not (OUT / "AppStore").exists(), "Existing delivery, choose a clean directory")
    with tempfile.TemporaryDirectory(dir=OUT) as t:
        stage = Path(t) / "AppStore"
        stage.mkdir()
        package(stage, tournament)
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
