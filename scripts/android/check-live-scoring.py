#!/usr/bin/env python3
"""Verify fourth-ball ART traces and compare native scorebook layouts.

--before expects the pre-KMP scorebook. Add --before-kmp for two builds
that both use the common reducer. --pixels compares all but the clocks.
"""
from pathlib import Path
from struct import iter_unpack, unpack_from
from xml.etree import ElementTree
import re
import sys


def entries(path):
    """Count actual method entries, not just names present in a dex or trace dictionary."""
    with path.open("rb") as trace:
        lines = []
        for line in trace:
            if line == b"*end\n":
                break
            lines.append(line)
        header = b"".join(lines)
        assert b"data-file-overflow=false" in header, f"Truncated ART trace: {path}"
        methods = {}
        for line in header.split(b"*methods\n", 1)[1].splitlines():
            key, owner, name, *_ = line.decode(errors="replace").split("\t")
            owner = owner.replace("/", ".").removeprefix("L").removesuffix(";")
            if owner.startswith("cc.baseballmaster."):
                methods[int(key, 16)] = owner + "." + name
        # Android 12 dual-clock ART records. Stream blocks rather than loading
        # millions of framework method entries into the host interpreter.
        meta = trace.read(32)
        assert unpack_from("<4sHH", meta) == (b"SLOW", 3, 32)
        assert unpack_from("<H", meta, 16) == (14,)
        while block := trace.read(14 * 32768):
            for (method,) in iter_unpack("<2xI8x", block):
                if method & 3 == 0 and method in methods:
                    yield methods[method]


def check_trace(directory, shared):
    trace = list(entries(directory / "walk.trace"))
    required = ["scorekeeper.GameRepository.pitch", "core.MatchEngine.apply"]
    if shared:
        assert "cc.baseballmaster.core.Session.pitch" not in trace
        required += [
            "scoring.live.MatchEngine.apply",
            "scoring.live.Session.pitch", "scoring.rules.LiveScoring.pitch",
            "scoring.rules.LiveScoring.resolve", "scoring.rules.LiveScoring.nextBatter",
        ]
        forced = trace.count("cc.baseballmaster.scoring.rules.LiveScoring.forcedDestination")
        assert forced == 3, ("forced runners", forced)
        print(directory.name, "scoring.rules.LiveScoring.forcedDestination", forced)
    else:
        required.append("core.Session.pitch")
        assert not any(".scoring.rules.LiveScoring." in entry for entry in trace)
    for method in required:
        calls = trace.count("cc.baseballmaster." + method)
        assert calls == 1, (directory.name, method, calls)
        print(directory.name, method, calls)


def stored_situations(directory):
    lines = (directory / "device.log").read_text().splitlines()
    states = [line.split(": ", 1)[1] for line in lines if "BMLive" in line and " pitches=" in line]
    assert [s.split()[0] for s in states] == ["ready", "walk", "undo", "redo", "wild", "reopened", "next"]
    return states


def geometry(path):
    controls = {
        "pitch-ball", "pitch-calledStrike", "pitch-swingingStrike", "pitch-foul",
        "record-play", "record-runner", "record-special", "undo", "redo",
        "open-state-correction", "open-substitutions", "end-half", "finish-game",
    }
    players = set("赵一鸣 高博文 邵子谦 何俊熙 梁天佑 彭奕辰 罗凯 杜明泽 郑文轩".split())
    found = {}
    app = []
    for node in ElementTree.parse(path).iter("node"):
        if node.get("package") != "cc.baseballmaster.scorekeeper.preview":
            continue
        # Compare the entire app accessibility tree apart from live elapsed time.
        props = dict(node.attrib)
        if re.fullmatch(r"正 \d+:\d{2}", props.get("text", "")):
            props["text"] = "正"
        app.append(props)
        name = node.get("resource-id")
        if name not in controls:
            name = node.get("text")
            if name not in players:
                continue
        # The current pitcher can also appear as a separate label below the diamond.
        found.setdefault(name, []).append((node.get("bounds"), node.get("enabled")))
    assert found.keys() == controls | players, (path, (controls | players) - found.keys())
    return found, app


def check_pixels(root, scene):
    """Read the raw Pixel 5 PNGs, ignoring just the two running clocks."""
    from PIL import Image, ImageChops

    def load(mode):
        with Image.open(root / mode / "screens" / f"android-{scene}.png") as image:
            assert image.size == (1080, 2340)
            return image.convert("RGB")

    delta = ImageChops.difference(load("before"), load("after"))
    # Android may move its clock after boot. Use measured accessibility bounds
    # rather than a hard-coded status bar mask. The modal has no game timer.
    clocks = {}
    layout = "ready" if scene == "decision" else scene
    for mode in ["before", "after"]:
        nodes = ElementTree.parse(root / mode / "layout" / (layout + ".xml")).iter("node")
        for node in nodes:
            if node.get("resource-id") == "com.android.systemui:id/clock":
                label = "system"
            elif scene != "decision" and re.fullmatch(r"正 \d+:\d{2}", node.get("text", "")):
                label = "game"
            else:
                continue
            clocks.setdefault(label, []).append(tuple(map(int, re.findall(r"\d+", node.get("bounds")))))
    assert len(clocks) == (1 if scene == "decision" else 2)
    y = 0
    for name in ["system", "game"]:
        if name not in clocks:
            continue
        assert len(clocks[name]) == 2
        x1, y1, x2, y2 = zip(*clocks[name])
        left, top, right, bottom = min(x1), min(y1), max(x2), max(y2)
        for box in [(0, y, 1080, top), (0, top, left, bottom), (right, top, 1080, bottom)]:
            assert delta.crop(box).getbbox() is None, (scene, "pixel difference in", box)
        y = bottom
    assert delta.crop((0, y, 1080, 2340)).getbbox() is None, scene
    print(scene, "identical outside clocks")


if __name__ == "__main__":
    root = Path(sys.argv[1])
    if "--before-kmp" in sys.argv:
        assert "--before" in sys.argv, "A KMP baseline requires two traces"
    check_trace(root / "after", True)
    saved = stored_situations(root / "after")
    if "--before" in sys.argv:
        check_trace(root / "before", "--before-kmp" in sys.argv)
        assert saved == stored_situations(root / "before"), "Stored score, revision or cursor changed"
        print(len(saved), "stored situations and journal positions match")
    for scene in ["ready", "walk", "undo", "redo", "wild", "reopened", "next"]:
        now, tree = geometry(root / "after/layout" / (scene + ".xml"))
        if "--before" in sys.argv:
            prior, prior_tree = geometry(root / "before/layout" / (scene + ".xml"))
            assert prior == now, (scene, {k: (prior[k], now[k]) for k in now if prior[k] != now[k]})
            assert tree == prior_tree, (scene, "scorebook accessibility tree changed")
        print(scene, len(now), "positions verified,", len(tree), "app nodes")
    if "--pixels" in sys.argv:
        assert "--before" in sys.argv, "Two builds are needed for pixel comparison"
        for scene in ["ready", "walk", "undo", "redo", "decision", "wild", "reopened", "next"]:
            check_pixels(root, scene)
