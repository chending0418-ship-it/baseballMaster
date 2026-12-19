#!/usr/bin/env python3
"""Read-only inventory of frozen native scoring samples. Never executes an engine."""
import argparse
import base64
import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "contracts/fixtures"
PARITY = FIXTURES / "android-parity"
EXCHANGE = FIXTURES / "ios-320-android-090"
# Pin the manifests and the fixtures without manifests to commit 8285ef38ed.
INDEX = "326cb31bd50d45d2c3e5d287c5159fa1ceba537a105861a30e23c283a40547ef"
COUNTS = {"scoring": (30, 179), "history": (6, 30), "remaining": (5, 33),
          "catalog": (68, 356), "": (3, 27)}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def load(path):
    return json.loads(path.read_bytes())


def verify(path, digest):
    require(hashlib.sha256(path.read_bytes()).hexdigest() == digest, f"SHA-256 mismatch: {path}")


def verify_list(path, expected_count):
    entries = path.read_text().splitlines()
    names = set()
    for line in entries:
        digest, name = line.split(maxsplit=1)
        require(name == Path(name).name and name not in names, f"bad entry: {path} {name}")
        verify(path.parent / name, digest)
        names.add(name)
    require(len(names) == expected_count, f"wrong file count: {path}")


def check_inventory():
    indexes = [PARITY / d / "manifest.json" for d in (*COUNTS, "performance", "backup")]
    indexes.extend([PARITY / "scope.json", PARITY / "stats/ios-season-reference.json",
                    PARITY / "team-archive/ios-team-reference.bmteam", EXCHANGE / "backup-sha256.txt",
                    EXCHANGE / "same-play-cases.json"])
    digest = hashlib.sha256()
    for path in sorted(indexes):
        digest.update(path.relative_to(FIXTURES).as_posix().encode() + b"\0")
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    require(digest.hexdigest() == INDEX, f"baseline index changed: {digest.hexdigest()}")

    for group, expected in COUNTS.items():
        folder = PARITY / group
        manifest = load(folder / "manifest.json")
        seen = set()
        steps = 0
        for row in manifest["files"]:
            path = folder / row["path"]
            require(path not in seen, f"duplicate: {path}")
            seen.add(path)
            verify(path, row["sha256"])
            data = load(path)
            require(data["schema"] == manifest["schema"] and data["mode"] == row["mode"], path)
            require(data["initial"] and len(data["steps"]) == row["steps"], path)
            command = "command" if group else "action"
            for index, step in enumerate(data["steps"], 1):
                require(command in step and data["initial"].keys() <= step["expected"].keys(),
                        f"incomplete step {index}: {path}")
            steps += len(data["steps"])
        counts = len(seen), len(seen) + steps
        require(counts == expected, f"wrong group or state count: {folder} {counts}")
        print(f"{group or 'pitch seeds'}   {counts[0]} initial + {steps} steps = {counts[1]} states")

    perf, = load(PARITY / "performance/manifest.json")["files"]
    path = PARITY / "performance" / perf["path"]
    verify(path, perf["sha256"])
    data = load(path)
    require(len(data["commands"]) == perf["steps"] and len(data["sources"]) == 7, path)
    backup = PARITY / "backup"
    catalog = load(backup / "manifest.json")
    verify(backup / catalog["fixture"], catalog["sha256"])
    for item in catalog["historicalFixtures"] + [v for v in catalog.values() if isinstance(v, dict)]:
        verify(backup / item["file"], item["sha256"])
    verify_list(EXCHANGE / "backup-sha256.txt", 7)
    require(len(load(EXCHANGE / "same-play-cases.json")["cases"]) == 10, "same-play cases")
    print("109 groups / 598 states + 27 seed states. 7 manifests, 7 return files and 10 same-play cases OK.")


def check_build38(base):
    for folder, count, digest in [
        ("exchange", 29, "5a2672801b61e50bfc4bc226e658d50538dc4ba8addfc89ee3fc001928e1f2eb"),
        ("split-er", 11, "0be01220136ffa67d01039a8e84e378c0a33f0b1f89b8b7ceb91b9471cc602d2"),
    ]:
        path = base / folder / "SHA256SUMS.txt"
        verify(path, digest)
        verify_list(path, count)
    plan = (ROOT / "ios/docs/plans/3.2.0 发布功能计划.md").read_text()
    rows = re.findall(r"^\| ([\w-]+\.bm(?:backup|android)) \| `([0-9a-f]{64})`", plan, re.M)
    require(len({name for name, _ in rows}) == 12, "Build 38 evidence index")
    for name, digest in rows:
        path, = [base / d / name for d in ("ios", "exchange", "split-er", "pro") if (base / d / name).is_file()]
        verify(path, digest)
    print("Build 38 local evidence OK. 12 release-plan entries and 29 + 11 list entries (overlapping).")
    check_c02(base)


def check_c02(base):
    """Compare known saved facts, not raw event counts across the platforms."""
    def games(name):
        packet = load(base / name)
        payload = base64.b64decode(packet["payload"], validate=True)
        require(hashlib.sha256(payload).hexdigest() == packet["checksum"], name)
        return json.loads(payload)["games"]

    identities = set()
    for name, runs, er, categories in [
        ("ios/ios-rulings.bmbackup", 2, 2, ["battedBall"]),
        ("exchange/ios-c02-forced.bmbackup", 1, 1, ["pitch", "battedBall"]),
        ("exchange/ios-c02-reviewed.bmbackup", 2, 1, ["battedBall"]),
    ]:
        row, = [g for g in games(name) if g["state"]["homeTeam"]["name"] == "C02"]
        game = row["state"]
        op = game["historyJournal"]["operations"][-1]
        identities.add((row["id"], op["id"]))
        events = {e["id"]: e["category"] for e in game["scoringEvents"]}
        require([events[k] for k in op["eventIDs"]] == categories, name)
        _, line = game["pitching"]
        require((line["pitches"], line["walks"], line["hits"]) == (4, 4, 0), name)
        require((sum(game["awayRunsByInning"]), line["earnedRuns"]) == (runs, er), name)
    require(len(identities) == 1, "C02 Apple operation identity changed")

    row, = games("exchange/C02.bmandroid")
    game = json.loads(row["payload"])
    line, = game["pitching"].values()
    require((line["pitches"], line["walks"], line["hits"], game["awayRuns"]) == (7, 1, 3, 2), "C02 Android")
    resumed, = [json.loads(g["payload"]) for g in games("exchange/android-c02-resumed.bmandroid")
                if g["id"] == game["id"]]
    require((resumed["balls"], resumed["strikes"], resumed["awayRuns"]) == (1, 1, 2), "C02 resumed")
    print("C02 saved totals (pitches, BB, H): Apple (4, 4, 0), Android (7, 1, 3). Compare deltas.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build38", type=Path, help="Optional Build 38 synthetic evidence directory")
    args = parser.parse_args()
    check_inventory()
    if args.build38:
        check_build38(args.build38)
    else:
        print("Build 38 external evidence not checked. Pass --build38 to require it.")
    print("Only the native fixtures were checked. No scoring or replay executed.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError) as error:
        sys.exit(f"Baseline verification failed: {error}")
