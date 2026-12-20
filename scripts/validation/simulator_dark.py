"""Switch a freshly booted test simulator to dark mode once, after SpringBoard settles."""
import argparse
import subprocess
import time
from uuid import UUID


def simctl(*args):
    return subprocess.check_output(["xcrun", "simctl", *args], text=True, timeout=20).strip()


def springboard_pid(device):
    for line in simctl("spawn", device, "launchctl", "list").splitlines():
        fields = line.split()
        if len(fields) == 3 and fields[2] == "com.apple.SpringBoard" and fields[0].isdigit():
            return int(fields[0])
    raise RuntimeError(f"{device}: SpringBoard is not running")


def set_dark(device):
    # On iOS 26.2, switching immediately after bootstatus crashed SpringBoard
    # in the wallpaper style callback. Never retry a switch on an unstable device.
    pid = springboard_pid(device)
    print(f"{device}: waiting for SpringBoard {pid} to settle", flush=True)
    time.sleep(12)
    mode = simctl("ui", device, "appearance")
    if mode not in ("light", "dark") or springboard_pid(device) != pid:
        raise RuntimeError(f"{device}: unstable SpringBoard or unknown appearance ({mode})")
    if mode == "light":
        simctl("ui", device, "appearance", "dark")
        time.sleep(4)
    if simctl("ui", device, "appearance") != "dark" or springboard_pid(device) != pid:
        raise RuntimeError(f"{device}: dark mode failed or SpringBoard restarted")
    print(f"{device}: {mode} -> dark, SpringBoard {pid} unchanged")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("device", type=UUID, help="UDID of the disposable simulator after bootstatus")
    set_dark(str(parser.parse_args().device).upper())
