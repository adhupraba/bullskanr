#!/usr/bin/env python3
"""Records ~3 s of the screen as raw frames while a command runs, and saves a grid of the distinct frames.
Use it to see an animation frame by frame (screenrecord only emits frames when the screen changes).

  scripts/device/frames.py out.png "input tap 539 2214"      # e.g. tap the Schedule tab
Env: ADB. Needs Pillow.
"""
import os, subprocess, sys, time
from PIL import Image, ImageDraw

ADB = os.environ.get("ADB", os.path.expanduser("~/Android/Sdk/platform-tools/adb"))
W, H = 360, 780


def main():
    out, action = sys.argv[1], sys.argv[2]
    rec = subprocess.Popen([ADB, "exec-out", "screenrecord", "--output-format=raw-frames", "--size", f"{W}x{H}",
                            "--time-limit", "3", "-"], stdout=subprocess.PIPE)
    time.sleep(1.0)
    subprocess.run([ADB, "shell", *action.split()], check=False)
    raw = rec.communicate(timeout=10)[0]
    n = len(raw) // (W * H * 3)
    frames = [Image.frombytes("RGB", (W, H), raw[i * W * H * 3:(i + 1) * W * H * 3]) for i in range(n)]
    keep = [0] + [i for i in range(1, n) if frames[i].tobytes() != frames[i - 1].tobytes()]
    sel = [frames[i].resize((180, 390)) for i in keep][:14]
    cols = 7
    grid = Image.new("RGB", (cols * 186, ((len(sel) + cols - 1) // cols) * 396), (255, 255, 255))
    for k, im in enumerate(sel):
        grid.paste(im, ((k % cols) * 186, (k // cols) * 396))
        ImageDraw.Draw(grid).text(((k % cols) * 186 + 3, (k // cols) * 396 + 3), str(keep[k]), fill=(255, 0, 0))
    grid.save(out)
    print(out, f"{n} frames, distinct: {keep}")


if __name__ == "__main__":
    main()
