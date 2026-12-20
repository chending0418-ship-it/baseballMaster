#!/usr/bin/env python3
"""Collect only native scoring desk screenshots. Source PNGs stay untouched in their platform worktrees."""
import argparse
import hashlib
import json
import struct
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "output/validation/3.3.0/kmp-live"
STEPS = [
    ("loaded", "满垒", "第 11 球后，三坏一好，满垒，双方都还没得分。"),
    ("walk", "四坏保送", "点一次坏球，三垒跑者回本垒。海浪 1 比 0 领先，仍然满垒。"),
    ("undo", "撤销", "比分回到 0 比 0，恢复到第 11 球后的三坏一好。"),
    ("redo", "恢复", "第 12 球重新生效，比分回到 1 比 0。"),
    ("decision", "补记暴投", "撤销保送，重新处理第 12 球。确认二垒跑者因暴投额外回到本垒。"),
    ("wild", "两人得分", "保送挤回一分，暴投再得一分。海浪 2 比 0 领先，投手共投 12 球。"),
    ("reopened", "重启续记", "重新打开同一场比赛，比分、垒位和投球数保持不变。"),
    ("strikeout", "三振", "继续记录三个好球，投手共投 15 球。一出局，海浪仍以 2 比 0 领先。"),
]
ANDROID = {"loaded": "ready", "strikeout": "next"}
EXTRA = [("opening", "开场"), ("full-count", "满球数"), ("first-walk", "首次保送")]
DEVICES = {"phone": "iPhone", "pad": "iPad", "android": "Android"}


def build(apple, android, dest):
    screenshots = {}
    manifest = {}
    for when in ("before", "after"):
        for device in DEVICES:
            folder = (android if device == "android" else apple) / when / "screens"
            names = [s[0] for s in STEPS]
            if device != "android":
                names.extend(s[0] for s in EXTRA)
            for step in names:
                label = ANDROID.get(step, step) if device == "android" else step
                original = folder / f"{device}-{label}.png"
                data = original.read_bytes()
                if data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR" or data[-8:-4] != b"IEND":
                    raise ValueError(f"Missing or corrupt PNG {original}")
                width, height = struct.unpack(">II", data[16:24])
                if min(width, height) < 640:
                    raise ValueError(f"Expected native resolution for {original}")
                key = f"{device}-{step}"
                rel = f"images/{when}/{key}.png"
                if when == "after":
                    before = manifest[f"images/before/{key}.png"]
                    if (width, height) != (before["width"], before["height"]):
                        raise ValueError(f"Device resolution changed for {key}")
                manifest[rel] = dict(source=original.name, width=width, height=height,
                                     sha256=hashlib.sha256(data).hexdigest())
                screenshots[rel] = original

    dest.mkdir(parents=True, exist_ok=True)
    # Keep the review page and ZIP usable offline without linking outside the output tree.
    for path, src in screenshots.items():
        target = dest / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(src.read_bytes())
    files = {"devices": DEVICES, "steps": STEPS, "extra": EXTRA, "images": manifest}
    (dest / "originals.json").write_text(json.dumps(files, indent=2, ensure_ascii=False) + "\n")
    page = Path(__file__).with_name("live-gallery.html").read_text()
    (dest / "screenshots.html").write_text(page.replace("__PROOF__", json.dumps(files, ensure_ascii=False)))
    with ZipFile(dest / "screenshots.zip", "w") as archive:
        for path in ["screenshots.html", "originals.json", *screenshots]:
            archive.write(dest / path, path)
    print(f"{len(screenshots)//2} pairs at {dest / 'screenshots.html'}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=ROOT.parent / "baseball-scorekeeper-android")
    parser.add_argument("--apple", type=Path, default=OUT)
    parser.add_argument("--dest", type=Path, default=OUT / "review")
    opts = parser.parse_args()
    build(opts.apple, opts.android_root / "output/validation/1.0.0/kmp-live", opts.dest)
