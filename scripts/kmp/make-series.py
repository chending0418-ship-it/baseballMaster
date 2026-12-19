#!/usr/bin/env python3
"""Independent 300-pitch oracle for the fixed nine-inning script in scoring-ab/native-baseline.md."""
import argparse
import datetime as dt
import json
from pathlib import Path

FIXTURE = Path(__file__).resolve().parents[2] / "contracts/season-play/series.json"
START = int(dt.datetime(2026, 12, 30, 1, tzinfo=dt.timezone.utc).timestamp() * 1000)


def series():
    requests, batch, trace = [], [], []
    header = dict(gameID="nine-innings", source="local", route="kmp-local", rulesVersion=1, createdAt=START,
                  away=[f"A{i}" for i in range(1, 11)], home=[f"B{i}" for i in range(1, 11)],
                  positions=[7, 8, 9, 3, 4, 5, 6, 2, 1], rules={"innings": 9})
    access = dict(writer="scorer", epoch=1, allowNew=True, canWrite=True)
    balls = strikes = pitches = strikeouts = 0
    slots = [0, 0]
    order = [header["away"][:9], header["home"][:9]]
    bases = ["", "", ""]
    on_mound = ["B9", "A9"]
    pitch_counts = dict(A9=0, B9=0, B10=0)
    pitch_ids = {}
    credited = corrected = False
    ended = False

    def line():
        side = min(17, strikeouts // 3) % 2
        return dict(revision=len(trace) + 1, pitches=pitches, inning=min(9, strikeouts // 6 + 1),
                    top=side == 0, outs=3 if strikeouts == 54 else strikeouts % 3,
                    balls=balls, strikes=strikes, batter=order[side][slots[side]], pitcher=on_mound[side],
                    bases=list(bases), awayRuns=int(credited), homeRuns=0,
                    pending="regulationHalf" if strikeouts == 54 and not ended else "", final=ended,
                    pitchCounts={p:n for p,n in pitch_counts.items() if n}, corrected=corrected)

    def operation(action, **args):
        nonlocal pitches, strikeouts, balls, strikes, credited, corrected, ended
        i = len(trace) + 1
        op = dict(id=f"o{i}", at=START + 1000 * i, action=action, **args)
        batch.append(op)
        if action in ("ball", "calledStrike"):
            pitches += 1
            pitch_ids[pitches] = op["id"]
            side = (strikeouts // 3) % 2
            pitch_counts[on_mound[side]] += 1
            balls += int(action == "ball")
            strikes += int(action == "calledStrike")
            if balls == 4 or strikes == 3:
                if balls == 4:
                    credited = bool(bases[2])
                    bases[:] = [order[side][slots[side]], *bases[:2]]
                else:
                    strikeouts += 1
                    if strikeouts % 3 == 0 and strikeouts < 54:
                        bases[:] = ["", "", ""]
                slots[side] = (slots[side] + 1) % 9
                balls = strikes = 0
        elif action == "pitcher":
            on_mound[0] = order[1][8] = "B10"
        elif action == "pinchRunner":
            order[0][0] = bases[0] = "A10"
        elif action == "correct":
            corrected = True
        elif action == "revert":
            corrected = False
        elif action == "confirm":
            ended = True
        else:
            raise ValueError(action)
        trace.append(dict(id=op["id"], action=action, **line()))

    def save(name):
        request = dict(version=1, gameID=header["gameID"], revision=len(trace) - len(batch),
                       access=dict(access), steps=list(batch))
        if not requests:
            request["opening"] = header
        expected = {k: v for k, v in trace[-1].items() if k not in ("id", "action")}
        requests.append(dict(name=name, request=request, expected=expected))
        batch.clear()

    for _ in range(4):
        operation("ball")
    save("firstWalk")
    operation("pitcher", playerID="B10")
    operation("pinchRunner", playerID="A10", position=1)
    save("substitutions")
    for _ in range(12):
        operation("ball")
    save("inherited")
    for k in range(54):
        for _ in range(3 if k < 14 else 2):
            operation("ball")
        for _ in range(3):
            operation("calledStrike")
        if pitches in (34, 52, 105, 120, 285, 300):
            save(f"pitch{pitches}")
        if pitches == 120:
            access["allowNew"] = False
            save("restored")
        if pitches == 285:
            operation("correct", target=pitch_ids[20], replacement="swingingStrike", reason="首个三振的第一好球改为挥空")
            save("corrected")
            operation("revert", reason="撤回上一更正")
            save("reverted")
    operation("confirm")
    save("final")
    assert pitches == 300 and len(trace) == 305 and len(requests) == 13
    assert pitch_counts == {"B9": 4, "A9": 141, "B10": 155}
    assert credited and ended and not corrected
    return requests, trace


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Regenerate the checked-in fixture")
    args = parser.parse_args()
    rows, trace = series()
    if args.write:
        body = "[\n" + ",\n".join("  " + json.dumps(row, ensure_ascii=False, separators=(",", ":"))
                                    for row in rows) + "\n]\n"
        FIXTURE.write_text(body)
    if json.loads(FIXTURE.read_text()) != rows:
        raise SystemExit("300-pitch inputs or independent expectations changed")
    print(f"{len(rows)} checkpoints, {len(trace)} operations, 300 pitches, A 1–0 B")
