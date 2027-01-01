#!/usr/bin/env python3
"""Repeated-run startup and tab-switch frame measurement using gfxinfo.

Requires an app that is already past onboarding on the attached device/emulator.
`wm size` overrides are not touched.

Usage:
    python3 infrastructure/android-build/measure_frames.py --serial emulator-5554 --runs 5

Record the printed medians in docs/build-results.md when comparing changes.
"""

import argparse
import re
import statistics
import subprocess
import time
import xml.etree.ElementTree as ET

PERCENTILES = ("50th", "90th", "95th", "99th")


def adb(serial, *args, check=True):
    result = subprocess.run(
        ["adb", "-s", serial, *args],
        capture_output=True,
        text=True,
        check=False,
    )
    if check and result.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def nav_points(serial):
    """Center points of the four navigation labels, in tab order."""
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = adb(serial, "shell", "cat", "/sdcard/ui.xml")
    root = ET.fromstring(xml)
    by_text = {}
    for node in root.iter("node"):
        text = node.get("text")
        if text in ("Home", "Discover", "History", "Settings") and text not in by_text:
            bounds = [int(v) for v in re.findall(r"\d+", node.get("bounds"))]
            by_text[text] = ((bounds[0] + bounds[2]) // 2, (bounds[1] + bounds[3]) // 2)
    missing = {"Home", "Discover", "History", "Settings"} - by_text.keys()
    if missing:
        raise RuntimeError(f"navigation not found (open the library first): missing {sorted(missing)}")
    return [by_text[name] for name in ("Discover", "History", "Settings", "Home")]


def parse_gfxinfo(text):
    def number(pattern):
        match = re.search(pattern, text)
        return float(match.group(1)) if match else float("nan")

    stats = {
        "frames": number(r"Total frames rendered: (\d+)"),
        "janky_pct": number(r"Janky frames: \d+ \(([\d.]+)%\)"),
    }
    for p in PERCENTILES:
        stats[f"p{p[:-2]}"] = number(rf"{p} percentile: (\d+)ms")
    return stats


def startup_ms(serial, component):
    out = adb(serial, "shell", "am", "start", "-W", "-n", component)
    match = re.search(r"TotalTime: (\d+)", out)
    if not match:
        raise RuntimeError(f"could not read TotalTime from: {out}")
    return int(match.group(1))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--runs", type=int, default=5)
    parser.add_argument("--package", default="dev.entangle.app")
    parser.add_argument("--component", default="dev.entangle.app/.MainActivity")
    parser.add_argument("--settle", type=float, default=3.0)
    parser.add_argument("--tab-wait", type=float, default=0.8)
    args = parser.parse_args()

    adb(args.serial, "shell", "am", "force-stop", args.package)
    adb(args.serial, "shell", "am", "start", "-n", args.component)
    time.sleep(args.settle)
    points = nav_points(args.serial)
    starts, frames, jank, p95 = [], [], [], []
    for run in range(1, args.runs + 1):
        adb(args.serial, "shell", "am", "force-stop", args.package)
        time.sleep(1)
        starts.append(startup_ms(args.serial, args.component))
        time.sleep(args.settle)
        adb(args.serial, "shell", "dumpsys", "gfxinfo", args.package, "reset")
        for x, y in points:
            adb(args.serial, "shell", "input", "tap", str(x), str(y))
            time.sleep(args.tab_wait)
        stats = parse_gfxinfo(adb(args.serial, "shell", "dumpsys", "gfxinfo", args.package))
        frames.append(stats["frames"])
        jank.append(stats["janky_pct"])
        p95.append(stats["p95"])
        print(
            f"run {run}: start={starts[-1]}ms frames={stats['frames']:.0f} "
            f"janky={stats['janky_pct']:.2f}% p50={stats['p50']:.0f} p95={stats['p95']:.0f} p99={stats['p99']:.0f}"
        )

    print(
        f"median over {args.runs} runs: start={statistics.median(starts):.0f}ms "
        f"frames={statistics.median(frames):.0f} janky={statistics.median(jank):.2f}% p95={statistics.median(p95):.0f}ms"
    )


if __name__ == "__main__":
    main()
