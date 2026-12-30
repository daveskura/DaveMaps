"""Puts your private places on a phone plugged in by USB. They go to that phone only, never into the app itself.

    python tools/send_private.py            (the only phone plugged in)
    python tools/send_private.py SERIAL     (one of several)

Works with the version installed from Android Studio. For other phones use SETUP, PRIVATE PLACES, LOAD.
"""
import json
import os
import subprocess
import sys

APP = "io.github.daveskura.davemaps"
FILE = os.path.join(os.path.dirname(__file__), "..", "private", "private_places.json")
ADB = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")


def adb(serial, *args, **more):
    return subprocess.run([ADB, "-s", serial, *args], capture_output=True, timeout=60, **more)


def main():
    data = open(FILE, "rb").read()
    try:
        places = json.loads(data.decode("utf-8-sig"))["places"]
        for p in places:
            if not p.get("name") or not (p.get("address") or ("lat" in p and "lon" in p)):
                sys.exit(f"Each place needs a name, and an address or lat and lon. Check: {p}")
    except (ValueError, KeyError, TypeError, AttributeError) as e:
        sys.exit(f"private_places.json has a mistake in it: {e}")
    lines = subprocess.run([ADB, "devices"], capture_output=True, text=True, timeout=30).stdout.splitlines()[1:]
    found = [l.split()[0] for l in lines if l.strip().endswith("device")]
    if len(sys.argv) > 1:
        found = [s for s in found if s == sys.argv[1]]
    else:
        found = [s for s in found if not s.startswith("emulator")]
    if len(found) != 1:
        sys.exit(f"Plug in one phone, or give its serial number. Found: {found or 'none'}")
    r = adb(found[0], "shell", f"run-as {APP} sh -c 'mkdir -p files && cat > files/private_places.json'", input=data)
    if r.returncode or r.stderr:
        sys.exit("Could not send: " + (r.stderr or r.stdout).decode(errors="replace"))
    adb(found[0], "shell", "am", "force-stop", APP)
    adb(found[0], "shell", "am", "start", "-n", f"{APP}/com.example.davemaps.MainActivity")
    print(f"{len(places)} private places sent to {found[0]}.")


if __name__ == "__main__":
    main()
