"""Freeze verified native sources for the five-tab 3.3.0 campaign. Original UI PNGs stay unmodified."""
from pathlib import Path
from hashlib import sha256
import json
import struct
import sys

root = Path(__file__).resolve().parents[2]
proof = root / "output/releases/3.3.0/proof"
dest = proof.parent / "tournament/proof/native"
dest.mkdir(parents=True, exist_ok=True)
tests = root / "output/validation/3.3.0"
live = tests / "statistics-live"
archives = json.loads((proof / "artwork-build3/manifest.json").read_text())["sources"]
sizes = {"iPhone-6.3": (1206, 2622), "iPad-13": (2064, 2752), "iPhone-6.9": (1320, 2868)}
desks = ["iphone-63/desk/screens/phone-loaded.png", "desk/screens/pad-loaded.png", "desk/screens/phone-loaded.png"]
entries = {}

def pin(key, src, digest, size, **meta):
    raw = src.read_bytes()
    if sha256(raw).hexdigest() != digest or struct.unpack(">II", raw[16:24]) != size:
        raise ValueError(src)
    entries[key] = dict(file=str(src.relative_to(root)), sha256=digest, pixels=size, **meta)
    (dest / key).write_bytes(raw)

def desk(key, name, size):
    src = proof / name
    pin(key, src, archives[str(src.relative_to(root))], size, origin="unchanged scoring screen, approved device capture")

binaries = set()
for (device, size), src in zip(sizes.items(), desks):
    if len(sys.argv) > 1 and device not in sys.argv[1:]:
        continue
    report=json.loads((live / (device + ".json")).read_text())
    if report['result']['result'] != 'Passed' or report['result']['passedTests'] != 4:
        raise ValueError("Run the full five-tab test on " + device)
    if 'tournaments' not in report['screens'] or 'personal-detail' not in report['screens']:
        raise ValueError(device)
    binaries.add(report["appSha256"])
    desk(device+"-loaded.png", src, size)
    for key in ("tournament", "cup", "player", "filter", "pdf"):
        shot=report['screens'][key]
        pin(device+'-'+key+'.png', live/shot['attachment'], shot['sha256'], size,
            model=report['model'], runtime=report['runtime'], binary=report['appSha256'])
    print(device, report['xcresult'])
if len(sys.argv) == 1:
    if len(binaries) != 1:
        raise ValueError("Different test binaries")
    desk("dark-loaded.png", "iphone-63-dark/official-desk/screens/dark-phone-loaded.png", sizes['iPhone-6.3'])
    verified = tests / "five-tabs"
    item = json.loads((verified/"proof.json").read_text())['iphone-tournament']
    pin("dark-tournament.png", verified / "五入口实测" / item['name'], item['sha256'], sizes['iPhone-6.3'], origin="five-tab dark regression")
    (dest / 'sources.json').write_text(json.dumps(entries, ensure_ascii=False, indent=2)+'\n')
