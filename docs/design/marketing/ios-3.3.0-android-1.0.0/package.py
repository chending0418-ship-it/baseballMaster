"""Build an offline review gallery and a publication package from verified exports."""
import hashlib
from html import escape
import json
from pathlib import Path
import shutil
import tempfile
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
OUT = HERE.parents[3] / "output/marketing/3.3.0-1.0.0"
FILM = OUT / "film"
DELIVERY = OUT / "交付"
ARCHIVE = OUT / "微信和小红书发布素材.zip"


def verify(value, filename):
    if not value:
        raise ValueError(str(filename))


def digest(file):
    with file.open("rb") as stream:
        sha = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(chunk)
    return sha.hexdigest()


def content():
    for item in json.loads((HERE / "assets.json").read_text())["sources"]:
        path = HERE / item["file"]
        verify(digest(path) == item["sha256"], path)
    for item in json.loads((HERE / "film/inputs.json").read_text()).values():
        path = HERE.parents[3] / item["file"]
        verify(digest(path) == item["sha256"], path)
    slides = json.loads((OUT / "wechat.json").read_text())
    verify([(row["w"], row["h"]) for row in slides] == [(1080, 1440)] * 4 + [(2350, 1000), (1080, 1080)], "微信图尺寸")
    for row in slides:
        path = OUT / "wechat" / row["file"]
        verify(digest(path) == row["sha256"], path)
        yield path, "微信"
    devices = json.loads((OUT / "devices.json").read_text())
    verify([(row["w"], row["h"]) for row in devices] == [(1080, 1440), (2350, 1000), (1080, 1080)], "双机版尺寸")
    for row in devices:
        path = OUT / "devices" / row["file"]
        verify(digest(path) == row["sha256"], path)
        yield path, "微信/双机版"
    movies = {"跨年杯-3D操作.mp4", "跨年杯-小红书.mp4", "跨年杯-封面.png"}
    for entry in (FILM / "SHA256SUMS").read_text().splitlines():
        sha, name = entry.split()
        movies.remove(name)
        path = FILM / name
        verify(digest(path) == sha, path)
        if name.endswith("mp4"):
            qa = json.loads((FILM / (path.stem + "-检查.json")).read_text())
            verify(qa["sha256"] == sha and qa["decodedFrames"] == 960 and qa["allTimestampsInOrder"] and qa["duration"] == 32
                   and qa["logoHoldFirstFrame"] == 908 and qa["logoHoldFrames"] == 52
                   and qa["decodedStereoSamples"] == 1536000 and qa["filename"] == name, name)
        yield path, "双版本演示" if "3D" in name else "小红书"
    verify(not movies, movies)
    for name in ("小红书.md", "微信公众号.md", "微信群与朋友圈.txt"):
        yield HERE / name, "小红书" if name.startswith("小红书") else "微信"


def main():
    files = list(content())
    with tempfile.TemporaryDirectory(dir=OUT) as temp:
        stage = Path(temp)
        for source, channel in files:
            folder = stage / channel
            folder.mkdir(exist_ok=True)
            shutil.copyfile(source, folder / source.name)
        page = (HERE / "预览.html").read_text()
        for token, filename in [("NOTE", "小红书.md"), ("WECHAT", "微信公众号.md"), ("CHAT", "微信群与朋友圈.txt")]:
            text = (HERE / filename).read_text().strip().removeprefix("# ").replace("\n## ", "\n").replace("*", "")
            if token == "WECHAT":
                text = text.replace("[图片来源](", "").replace(") · [许可说明](", "\n").removesuffix(")")
            page = page.replace("{{" + token + "}}", escape(text))
        (stage / "index.html").write_text(page)
        for source, channel in files:
            verify(channel + "/" + source.name in page, source.name)
        checks = [digest(path) + "  " + path.relative_to(stage).as_posix() for path in sorted(stage.rglob("*")) if path.is_file()]
        (stage / "SHA256SUMS").write_text("\n".join(checks) + "\n")
        with ZipFile(ARCHIVE.with_suffix(".tmp"), "w") as package:
            for path in sorted(stage.rglob("*")):
                if path.is_file():
                    package.write(path, "棒球比赛记录大师-跨年杯/" + path.relative_to(stage).as_posix())
        with ZipFile(ARCHIVE.with_suffix(".tmp")) as package:
            verify(package.testzip() is None and len(package.namelist()) == 17, "压缩包复核")
        if DELIVERY.exists():
            # Keep unrelated edits intact. Overwrite only the named export files.
            shutil.copytree(stage, DELIVERY, dirs_exist_ok=True)
        else:
            stage.rename(DELIVERY)
        ARCHIVE.with_suffix(".tmp").replace(ARCHIVE)
        print(ARCHIVE, digest(ARCHIVE))


if __name__ == "__main__":
    main()
