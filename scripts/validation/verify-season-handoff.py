"""Cross-check the synthetic files and both Apple receipt logs, not just test exit codes."""
import argparse
from base64 import b64decode
from hashlib import sha256
import json
from pathlib import Path


def require(condition, name):
    if not condition:
        raise ValueError(f"Incomplete or inconsistent handoff: {name}")


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def payload(path):
    header = json.loads(path.read_bytes())
    data = b64decode(header["payload"], validate=True)
    require(sha256(data).hexdigest() == header["checksum"], path)
    require(header["version"] == (7 if path.suffix == ".bmbackup" else 4), path)
    decoded = json.loads(data)
    book = decoded["seasonBook"]
    cup, = book["cups"]
    require(book["version"] == 1 and len(cup["members"]) == 2 and
            len(book["teamLinks"]) == len(book["playerLinks"]) == 1, path)
    ids = [g["id"].lower() for g in decoded["games"]]
    require(len(ids) == len(set(ids)) == 2 and set(ids) == set(cup["members"]), path)
    return decoded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("apple", "android", "device", "fold", "phone-receipt", "pad-receipt"):
        parser.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    a, b = args.apple, args.android
    repeat = b / "recheck"
    returned = b / "apple-original.bmbackup"
    require(digest(a / "apple.bmbackup") == digest(returned), "unaltered source")
    files = [returned, b / "apple-return.bmbackup", b / "apple-device.bmandroid",
             b / "native-device.bmandroid", args.device / "device.bmandroid", args.device / "device-return.bmbackup",
             repeat / "apple-return-continued.bmbackup", repeat / "native-return-received.bmandroid"]
    expected = {p.name: digest(p) for p in files}
    original, renamed, renamed_device, native, mobile, mobile_apple, continued, after = map(payload, files)
    require(original == mobile_apple and original["seasonBook"] == mobile["seasonBook"], "device return")
    require(renamed["seasonBook"] == renamed_device["seasonBook"] == continued["seasonBook"], "rename")
    require(original["seasonBook"]["cups"][0]["name"] == "冬季杯" and
            renamed["seasonBook"]["cups"][0]["name"] == "安卓联调杯", "cup names")
    require({**original, "seasonBook": renamed["seasonBook"]} == renamed, "rename also modified game data")
    before = {g["id"]: g["state"] for g in original["games"]}
    def ids(state):
        return [row["id"] for row in state["historyJournal"]["operations"]]

    changes = []
    for game in continued["games"]:
        old, new = before[game["id"]], game["state"]
        require(ids(new)[:len(ids(old))] == ids(old), "journal prefix")
        changes.append((new["balls"] - old["balls"], len(ids(new)) - len(ids(old))))
    require(sorted(changes) == [(0, 0), (1, 1)], "continued pitch")
    require(native["seasonBook"] == payload(a / "native-return.bmbackup")["seasonBook"] == after["seasonBook"],
            "native round trip")

    def operation_ids(device):
        return {row["id"]: [step["id"] for step in json.loads(row["payload"])["journal"]] for row in device["games"]}

    native_ids = operation_ids(native)
    require(all(len(x) == 1 for x in native_ids.values()) and native_ids == operation_ids(after), "native operations")
    receipts = {}
    for model, path in (("iPhone", args.phone_receipt), ("iPad", args.pad_receipt)):
        receipt = json.loads((path / "result.json").read_bytes())
        require(receipt["model"].startswith(model) and receipt["inputs"] == expected and
                "0 failures" in receipt["tests"], path)
        log = (path / "tests.log").read_text()
        for filename, checksum in expected.items():
            require(f"SEASON_READ {filename} {checksum} " in log, filename)
        receipts[model] = receipt["application"]
    require(len(set(receipts.values())) == 1, "Apple binary")
    phone = json.loads((args.device / "summary.json").read_bytes())
    fold = json.loads((args.fold / "summary.json").read_bytes())
    require(phone["passed"] and fold["passed"] and fold["apks"] == phone["apks"] and
            phone["input"] == fold["input"] == digest(returned), "AVD source or packages")
    for direction in ("open-to-cover", "cover-to-open"):
        for name in ("device-return.bmbackup", "device.bmandroid"):
            key = direction + "-" + name
            require(expected[name] == digest(args.fold / key) == fold["files"][key], key)
    print(json.dumps(dict(verified=True, appleApplications=receipts, apks=phone["apks"],
                          inputSha256=expected, nativeJournal=native_ids, pitchDelta=changes), indent=2))


if __name__ == "__main__":
    main()
