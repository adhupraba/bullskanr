#!/usr/bin/env python3
"""Drives the app through the screens a person uses, for recording the Baseline Profile (scripts/baseline-profile.sh).

  scripts/device/journeys.py [rounds]     default 3 rounds; each starts the app cold

Only navigates, scrolls and touches UI-only state (chart range, news filter, expanders): it never changes settings,
the watchlist or holdings, so it is safe on the phone with the user's real data.
"""
import os, subprocess, sys, time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ui  # noqa: E402  (scripts/device/ui.py)

PKG = "dev.bullskanr.dev"  # the dev app that scripts/install.sh puts on the phone


def sh(*a):
    subprocess.run([ui.ADB, "shell", *a], capture_output=True, check=False)


def fling(times, up=True):
    for _ in range(times):
        sh("input", "swipe", "540", *(("1800", "600") if up else ("600", "1800")), "250")
        time.sleep(0.4)


def find(text):
    """Bounds of the first element whose text/description starts with [text], or None."""
    for t, b, _, _ in ui.nodes():
        if t == text or t.startswith(text):
            return b
    return None


def tap(text, wait=1.0):
    b = find(text)
    if b:
        sh("input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2))
        time.sleep(wait)
    return b is not None


def scroll_to_and_tap(text, max_flings=8, wait=1.5):
    for _ in range(max_flings):
        if tap(text, wait):
            return True
        sh("input", "swipe", "540", "1700", "540", "1100", "300")
        time.sleep(0.6)
    return False


def stock_page(symbol):
    if not tap(symbol, 2.0):
        return
    for r in ("1M", "1Y", "3M"):
        tap(r, 0.8)
    caption = find("Past ")
    if caption:  # scrub the chart: it sits just above its caption
        y = str(caption[1] - 120)
        sh("input", "swipe", "150", y, "950", y, "900")
        time.sleep(0.5)
    fling(4)
    if scroll_to_and_tap("See all"):
        fling(3)
        fling(3, up=False)
        if tap("Latest", 0.6):
            tap("Biggest impact first", 0.8)
            fling(2)
            fling(2, up=False)
        if tap("Impact", 0.6):
            tap("Latest first", 0.8)
        tap("Positive", 0.8)
        fling(2)
        fling(2, up=False)
        tap("All", 0.8)
        sh("input", "keyevent", "4")
        time.sleep(1.0)
    fling(5, up=False)
    sh("input", "keyevent", "4")
    time.sleep(1.5)


def schedule_tab():
    if not tap("Schedule", 1.5):
        return
    fling(2)
    if scroll_to_and_tap("Show steps", wait=1.0):
        scroll_to_and_tap("Show technical log", wait=1.0)
        fling(3)
        fling(3, up=False)
        scroll_to_and_tap("Hide technical log", wait=0.8)
        scroll_to_and_tap("Hide steps", wait=0.8)
    fling(6, up=False)


def model_tab():
    if not tap("Model", 1.5):
        return
    # Scroll through the on-device model catalog cards before opening Advanced.
    fling(2)
    if scroll_to_and_tap("Advanced", wait=1.0):
        fling(3)
        fling(6, up=False)
        scroll_to_and_tap("Advanced", wait=1.0)
    fling(6, up=False)


def one_round():
    sh("am", "force-stop", PKG)
    time.sleep(1)
    sh("am", "start", "-W", "-n", f"{PKG}/.MainActivity")
    time.sleep(3)
    fling(3)
    fling(3, up=False)
    symbols = [t for t, b, click, _ in ui.nodes() if t.isupper() and t.isalnum() and len(t) > 2][:2]
    for s in symbols:
        stock_page(s)
    schedule_tab()
    model_tab()
    tap("Stocks", 1.0)


if __name__ == "__main__":
    rounds = int(sys.argv[1]) if len(sys.argv) > 1 else 3
    for i in range(rounds):
        print(f"round {i + 1}/{rounds}", flush=True)
        one_round()
