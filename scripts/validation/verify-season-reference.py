#!/usr/bin/env python3
"""Check the read-only season projection against the original synthetic Swift export."""
import argparse
import hashlib
import json
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2] / "contracts"
SOURCE = ROOT / "fixtures/android-parity/stats/ios-season-reference.json"
TARGET = ROOT / "statistics-c/legacy.json"
SOURCE_SHA256 = "2e41185af95a251cfe4622b791c7f6c5eb7f2bbf9b5f26b54775e3b6b6969f2f"

# AndroidScoringScenario.canonical().lines omits all-zero lines. This list covers
# only the non-optional fields in that specific export, never generic legacy data.
FIELDS = {
    "batting": "plateAppearances atBats runs hits doubles triples homeRuns runsBattedIn "
               "walks hitByPitch strikeouts stolenBases caughtStealing sacrifices",
    "pitching": "outsRecorded battersFaced hits runs earnedRuns walks hitByPitch "
                "strikeouts wildPitches pitches strikes",
    "fielding": "putouts assists errors doublePlays",
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def convert(blob):
    require(hashlib.sha256(blob).hexdigest() == SOURCE_SHA256, "Frozen Swift source changed")
    old = json.loads(blob)
    start = old["initialGame"]
    first, last = old["steps"]
    final = last["expected"]
    require(start["rules"]["mode"] == "standard", "Unexpected mode")
    require(first["command"]["outcome"] == "homeRun" and not first["expected"]["isFinal"]
            and last["command"]["kind"] == "finish" and final["isFinal"], "Unexpected play sequence")
    # The old Android test supplies createdAt as its fallback. The source lacks
    # an actual match timestamp or zone. Do not promote this to an actualMs.
    day = datetime.fromtimestamp(old["createdAt"] // 1000, timezone(timedelta(hours=8))).date()
    year = old["year"]
    require(day.year == year, "Fixture fallback date is outside the exported year")
    game = {
        "id": start["id"], "source": start["id"], "access": "local",
        "date": day.isoformat(), "mode": "baseball", "status": "final",
        "awayRuns": final["awayRuns"], "homeRuns": final["homeRuns"], "players": [],
    }
    teams = []
    for side in ("away", "home"):
        team = start[side]
        game[side] = team["id"]
        teams.append({"id": team["id"], "name": team["name"]})
        lineup = final[side + "Order"]
        require(lineup == start[side + "Order"] and len(set(lineup)) == 9, "Expected nine starters")
        roster = {p["id"]: p for p in team["players"]}
        for player_id in lineup:
            member = roster[player_id]
            player = {"team": team["id"], "id": player_id, "name": member["name"], "number": member["number"]}
            for category, names in FIELDS.items():
                line = final[category].get(player_id)
                player[category] = line if line is not None else dict.fromkeys(names.split(), 0)
            game["players"].append(player)
    # Only the final game projection goes to the engine. Keep the independently
    # exported iOS season totals out of the input.
    query = {"team": game["away"], "from": f"{year}-01-01", "to": f"{year}-12-31"}
    request = {"version": 1, "teams": teams, "games": [game], "query": query}
    return {"sourceSha256": SOURCE_SHA256, "request": request, "expected": old["expected"]}


def check_oracle(case):
    # One solo home run in the top of the first, followed by a scorer decision.
    expected = {"games": 1, "wins": 1, "losses": 0, "ties": 0, "runs": 1, "runsAllowed": 0}
    for category, names in FIELDS.items():
        expected[category] = dict.fromkeys(names.split(), 0)
    expected["batting"].update(plateAppearances=1, atBats=1, runs=1, hits=1, homeRuns=1, runsBattedIn=1)
    require(case["expected"] == expected, "Manual visitor totals disagree with the Swift export")
    game, = case["request"]["games"]
    away = [p for p in game["players"] if p["team"] == game["away"]]
    for category, names in FIELDS.items():
        observed = {name: sum(p[category][name] for p in away) for name in names.split()}
        require(observed == expected[category], f"Unexpected visitor {category}")
    pitcher = next(p for p in game["players"] if p["team"] == game["home"] and p["pitching"]["pitches"])
    require(pitcher["pitching"] == dict(expected["pitching"], pitches=1, strikes=1, battersFaced=1,
                                       hits=1, runs=1, earnedRuns=1), "Unexpected home pitching")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Regenerate only contracts/statistics-c/legacy.json")
    args = parser.parse_args()
    case = convert(SOURCE.read_bytes())
    check_oracle(case)
    content = (json.dumps(case, ensure_ascii=False, indent=2) + "\n").encode()
    if args.write:
        TARGET.write_bytes(content)
    require(TARGET.read_bytes() == content, "legacy.json differs from the deterministic projection")
    print("Swift source SHA-256 and legacy.json match. 18 starters, 35 visitor totals and home pitching checked.")
    print("This check does not execute KMP. Run LegacySeasonTest on JVM and Apple separately.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, StopIteration) as error:
        sys.exit(f"Season reference failed: {error}")
