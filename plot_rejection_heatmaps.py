#!/usr/bin/env python3
"""Plot the FaceOsLab rejection threshold sweep from probe_scores.csv."""

import argparse
import csv
import json
from pathlib import Path

import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
from matplotlib.colors import PowerNorm
from matplotlib.lines import Line2D
from matplotlib.ticker import PercentFormatter
import numpy as np


APP_DEFAULT = (0.52, 0.06)
METRICS = (
    ('correct_identification', 'Registered correct identification rate', 'viridis'),
    ('false_acceptance', 'Unregistered false acceptance rate', 'magma'),
    ('combined_score', 'Combined score', 'cividis'),
)


def read_rows(path, partition):
    required = {'partition', 'split', 'identity', 'candidate', 'top1', 'gap'}
    with path.open(encoding='utf-8-sig', newline='') as source:
        reader = csv.DictReader(source)
        missing = required.difference(reader.fieldnames or [])
        if missing:
            raise ValueError(f'Missing CSV columns: {", ".join(sorted(missing))}')
        rows = [row for row in reader if row['partition'] == partition]
    if {row['split'] for row in rows} != {'registered', 'unregistered'}:
        raise ValueError(f'{partition} must contain both registered and unregistered samples')
    return rows


def calculate_metrics(rows, thresholds, min_gaps):
    registered = np.array([row['split'] == 'registered' for row in rows])
    correct = registered & np.array([row['identity'] == row['candidate'] for row in rows])
    unknown = ~registered
    top1 = np.array([float(row['top1']) if row['top1'] else -np.inf for row in rows])
    gaps = np.array([float(row['gap']) if row['gap'] else -np.inf for row in rows])

    passes_threshold = (top1[:, None] >= thresholds).astype(np.int32)
    passes_gap = (gaps >= min_gaps[:, None]).astype(np.int32)
    # Blank scores fail both tests, but their rows still count in the denominators.
    identification = (passes_gap[:, correct] @ passes_threshold[correct]) / registered.sum()
    false_acceptance = (passes_gap[:, unknown] @ passes_threshold[unknown]) / unknown.sum()
    return identification, false_acceptance, identification * (1 - false_acceptance)


def plot_metric(path, metric, values, thresholds, gaps, partition, counts, selected):
    key, title, palette = metric
    fig, ax = plt.subplots(figsize=(7.1, 4.7), constrained_layout=True)
    # Expand half a grid step at each edge so each cell is centered on its tested values.
    extent = (thresholds[0] - .0005, thresholds[-1] + .0005, gaps[0] - .005, gaps[-1] + .005)
    norm = PowerNorm(gamma=.5 if key == 'false_acceptance' else 1, vmin=0, vmax=1)
    heatmap = ax.imshow(values, origin='lower', aspect='auto', interpolation='nearest',
                        extent=extent, cmap=palette, norm=norm)
    colorbar = fig.colorbar(heatmap, ax=ax, pad=.028)
    if key == 'false_acceptance':
        colorbar.set_ticks([0, .01, .05, .20, .50, 1])
    else:
        colorbar.set_ticks(np.linspace(0, 1, 6))
    colorbar.formatter = PercentFormatter(xmax=1, decimals=0)
    colorbar.update_ticks()

    registered, unknown = counts
    subtitle = f'{partition.capitalize()} set  |  {registered} registered, {unknown} unregistered'
    ax.set_title(f'{title}\n{subtitle}', loc='left', fontsize=11, linespacing=1.5)
    ax.set_xlabel('Top-1 similarity threshold')
    ax.set_ylabel('Minimum top-1 minus top-2 score gap')
    ax.set_yticks(np.arange(0, .201, .04))

    legend = []
    for point, marker, label in [(selected, 'o', 'Calibration selection'), (APP_DEFAULT, 's', 'App default')]:
        if point is None:
            continue
        threshold, gap = point
        if not (thresholds[0] <= threshold <= thresholds[-1] and gaps[0] <= gap <= gaps[-1]):
            continue
        ax.scatter(threshold, gap, marker=marker, s=62, facecolor='white', edgecolor='#151515',
                   linewidth=1.3, zorder=3, clip_on=False)
        legend.append(Line2D([], [], marker=marker, linestyle='none', markerfacecolor='white',
                             markeredgecolor='#151515', label=f'{label} ({threshold:.3f}, {gap:.2f})'))
    if legend:
        ax.legend(handles=legend, loc='upper right', fontsize=8, framealpha=.94)

    fig.savefig(path, dpi=300)
    plt.close(fig)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scores', type=Path, default=Path('edgeface-rejection-results/probe_scores.csv'))
    parser.add_argument('--output', type=Path, default=Path('edgeface-rejection-results/heatmaps'))
    parser.add_argument('--partition', choices=('calibration', 'test'), default='calibration')
    parser.add_argument('--threshold-range', type=float, nargs=2, metavar=('MIN', 'MAX'), default=(0, 1.001),
                        help='Plot a subset of the original 0.001 threshold grid')
    args = parser.parse_args()
    lower, upper = args.threshold_range
    if not 0 <= lower < upper <= 1.001:
        parser.error('--threshold-range must satisfy 0 <= MIN < MAX <= 1.001')

    thresholds = np.arange(1002) / 1000
    thresholds = thresholds[(thresholds >= lower) & (thresholds <= upper)]
    if not thresholds.size:
        parser.error('--threshold-range contains no points on the 0.001 grid')
    gaps = np.arange(21) / 100

    selected = None
    rule_path = args.scores.with_name('selected_rule.json')
    try:
        rows = read_rows(args.scores, args.partition)
        values = calculate_metrics(rows, thresholds, gaps)
        if rule_path.is_file():
            rule = json.loads(rule_path.read_text(encoding='utf-8-sig'))
            selected = float(rule['threshold']), float(rule['gap'])
    except (OSError, ValueError, KeyError) as error:
        parser.error(str(error))

    registered_count = sum(row['split'] == 'registered' for row in rows)
    counts = registered_count, len(rows) - registered_count
    args.output.mkdir(parents=True, exist_ok=True)
    for metric, surface in zip(METRICS, values):
        path = args.output / f'{args.partition}_{metric[0]}.png'
        plot_metric(path, metric, surface, thresholds, gaps, args.partition, counts, selected)
        print(path)


if __name__ == '__main__':
    main()
