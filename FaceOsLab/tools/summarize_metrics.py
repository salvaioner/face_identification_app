"""Summarize Android frame CSVs by run and configuration using the standard library."""
import argparse
from collections import Counter, defaultdict
import csv
import math
from pathlib import Path
from statistics import mean


CONFIG = ("process_mode", "ort_threads", "inflight_limit", "recognizer_precision")
DURATIONS = ("detect_ns", "crop_ns", "pad_ns", "identity_ns")
ENDPOINTS = {
    "callback_to_ui": ("callback_ns", "displayed_ns"),
    "queue": ("queued_ns", "started_ns"),
    "ipc_rtt": ("ipc_send_ns", "ipc_reply_ns"),
}


def summarize(rows):
    counts = Counter(row["outcome"] for row in rows)
    good = [row for row in rows if row["outcome"] not in {"error", "dropped", "cancelled"}
            and int(row["displayed_ns"]) > 0]
    eligible = len(rows) - counts["cancelled"]
    callbacks = [int(row["callback_ns"]) for row in rows]
    duration = (max(callbacks) - min(callbacks)) / 1e9
    fps = f"{len(good) / duration:.2f}" if duration > 0 else "n/a"
    drop_rate = f"{counts['dropped'] / eligible:.1%}" if eligible else "n/a"
    print(f"  records={len(rows)}  effective FPS={fps}  app drop rate={drop_rate}"
          f"  outcomes={dict(counts)}")
    series = {name: [int(row[name]) for row in good if int(row[name]) > 0] for name in DURATIONS}
    for name, (start, end) in ENDPOINTS.items():
        series[name] = [int(row[end]) - int(row[start]) for row in good
                        if 0 < int(row[start]) <= int(row[end])]
    for name, samples in series.items():
        if not samples:
            continue
        samples.sort()
        p50 = samples[math.ceil(len(samples) * .50) - 1]
        p95 = samples[math.ceil(len(samples) * .95) - 1]
        print(f"  {name:18s} n={len(samples):5d}  mean={mean(samples) / 1e6:8.2f}"
              f"  P50={p50 / 1e6:8.2f}  P95={p95 / 1e6:8.2f} ms")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path, nargs="+")
    for path in parser.parse_args().csv:
        groups = defaultdict(list)
        with path.open(encoding="utf-8-sig", newline="") as stream:
            for row in csv.DictReader(stream):
                if "recognizer_precision" not in row and "sface" in row:
                    row["recognizer_precision"] = row["sface"]
                groups[tuple(row[key] for key in CONFIG)].append(row)
        for config, rows in groups.items():
            print(path.name, " ".join(f"{name}={value}" for name, value in zip(CONFIG, config)))
            summarize(rows)


if __name__ == "__main__":
    main()
