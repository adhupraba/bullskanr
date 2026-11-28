#!/usr/bin/env python3
"""Tiny adb UI driver for checking the app on the USB-connected phone (release build, so no run-as).

  scripts/device/ui.py dump [filter]      visible texts with bounds (uiautomator)
  scripts/device/ui.py tap "text" [nth]   tap the element whose text/content-desc matches
  scripts/device/ui.py tapxy X Y          tap real screen coordinates (screenshots are half size: multiply by 2)
  scripts/device/ui.py swipe up|down      scroll (up = content moves up)
  scripts/device/ui.py type TEXT          type into the focused field
  scripts/device/ui.py shot NAME          screenshot to $SHOTS_DIR/NAME.png (default build/device-shots), 540 px wide
  scripts/device/ui.py back               system back
Env: ADB (default ~/Android/Sdk/platform-tools/adb), SHOTS_DIR.
"""
import html, os, re, subprocess, sys, time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ADB = os.environ.get("ADB", os.path.expanduser("~/Android/Sdk/platform-tools/adb"))
SHOTS = os.environ.get("SHOTS_DIR", os.path.join(ROOT, "build", "device-shots"))


def adb(*a):
    return subprocess.run([ADB, *a], capture_output=True, check=False).stdout


def nodes():
    raw = b""
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        raw = adb("exec-out", "cat", "/sdcard/ui.xml")
        if raw.strip().endswith(b"</hierarchy>"):
            break
        time.sleep(0.5)
    res = []
    for m in re.finditer(r"<node ([^>]*?)/?>", raw.decode("utf-8", "replace")):
        attrs = dict(re.findall(r'(\S+?)="([^"]*)"', m.group(1)))
        t = html.unescape(attrs.get("text", "")) or html.unescape(attrs.get("content-desc", ""))
        b = [int(x) for x in re.findall(r"\d+", attrs.get("bounds", "[0,0][0,0]"))]
        if t:
            res.append((t, b, attrs.get("clickable") == "true", attrs.get("selected") == "true"))
    return res


def main():
    cmd = sys.argv[1]
    if cmd == "shot":
        from PIL import Image
        os.makedirs(SHOTS, exist_ok=True)
        p = os.path.join(SHOTS, sys.argv[2] + ".png")
        open(p, "wb").write(adb("exec-out", "screencap", "-p"))
        im = Image.open(p)
        im.thumbnail((540, 1170))
        im.save(p)
        print(p)
    elif cmd == "dump":
        f = sys.argv[2].lower() if len(sys.argv) > 2 else ""
        for t, b, click, sel in nodes():
            if f in t.lower():
                print(f"{t[:110]!r} {b}{' click' if click else ''}{' SELECTED' if sel else ''}")
    elif cmd == "tap":
        want, nth = sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 0
        all_nodes = nodes()
        hits = [n for n in all_nodes if n[0] == want] or [n for n in all_nodes if want in n[0]]
        if len(hits) <= nth:
            print(f"NOT FOUND: {want!r}")
            sys.exit(1)
        b = hits[nth][1]
        x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
        adb("shell", "input", "tap", str(x), str(y))
        print(f"tapped {want!r} at {x},{y}")
    elif cmd == "tapxy":
        adb("shell", "input", "tap", sys.argv[2], sys.argv[3])
    elif cmd == "swipe":
        ys = ("1800", "700") if sys.argv[2] == "up" else ("700", "1800")
        adb("shell", "input", "swipe", "540", ys[0], "540", ys[1], "350")
    elif cmd == "type":
        adb("shell", "input", "text", sys.argv[2].replace(" ", "%s"))
    elif cmd == "back":
        adb("shell", "input", "keyevent", "4")


if __name__ == "__main__":
    main()
