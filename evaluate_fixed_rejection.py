#!/usr/bin/env python3
"""Evaluate the saved calibration rule and the original App rule on fresh photos."""

import argparse
from collections import Counter
import json
from pathlib import Path

from edge_reproduction import EdgePipeline, read_gallery, sha256
from select_edgeface_rejection import Evaluation, read_csv, score_probe, write_csv


APP_DEFAULT = (0.520, 0.06)


def load_probes(manifest, test_root, previous_manifest, roster, gallery_labels, expected):
    old = read_csv(previous_manifest)
    enrollment_hashes = {row['image_sha256'] for row in roster if row['chosen']}
    forbidden = enrollment_hashes | {row['sha256'] for row in old}
    previous_registered = {row['identity'].casefold() for row in old if row['split'] == 'registered'}
    gallery_names = set(gallery_labels)
    rows = read_csv(manifest)
    counts = Counter(row['split'] for row in rows)
    if counts != {'registered': expected, 'unregistered': expected}:
        raise ValueError(f'Expected {expected} samples per group, got {dict(counts)}')
    identities = set()
    for row in rows:
        label = row['identity']
        if label.casefold() in identities:
            raise ValueError(f'Identity appears twice in the independent test: {label}')
        identities.add(label.casefold())
        if (label in gallery_names) != (row['split'] == 'registered'):
            raise ValueError(f'Class disagrees with gallery membership: {label}')
        if row['split'] == 'registered' and label.casefold() in previous_registered:
            raise ValueError(f'Registered test identity appeared in the earlier experiment: {label}')
        path = test_root / row['image']
        checksum = sha256(path)
        if checksum != row['sha256'] or checksum in forbidden:
            raise ValueError(f'Unexpected or reused photo: {path}')
        forbidden.add(checksum)
        row.update(path=path, partition='independent_test')
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', type=Path, default=Path('FaceOsLab'))
    parser.add_argument('--build', type=Path, default=Path('edgeface-build'))
    parser.add_argument('--rule', type=Path, default=Path('edgeface-product-results/selected_rule.json'))
    parser.add_argument('--manifest', type=Path, default=Path('independent_test_manifest.csv'))
    parser.add_argument('--previous-manifest', type=Path, default=Path('evaluation_manifest.csv'))
    parser.add_argument('--test-root', type=Path, default=Path('.'))
    parser.add_argument('--output', type=Path, default=Path('edgeface-independent-results'))
    parser.add_argument('--count-per-group', type=int, default=300)
    parser.add_argument('--threads', type=int, default=2)
    args = parser.parse_args()
    if args.count_per_group < 1 or args.threads < 1:
        parser.error('Sample count and threads must be positive')

    rule = json.loads(args.rule.read_text(encoding='utf-8-sig'))
    threshold, gap = float(rule['threshold']), float(rule['gap'])
    gallery_path = args.build / 'edgeface-fp32.bin'
    roster_path = args.build / 'enrollment.csv'
    build = json.loads((args.build / 'build_report.json').read_text(encoding='utf-8-sig'))
    gallery_hash = sha256(gallery_path)
    if gallery_hash != rule['gallery_sha256'] or gallery_hash != build['gallery_sha256']:
        raise ValueError('Use the same gallery that generated selected_rule.json')
    if sha256(roster_path) != build['roster_sha256']:
        raise ValueError('Enrollment roster disagrees with the build report')
    labels, gallery = read_gallery(gallery_path)
    probes = load_probes(args.manifest, args.test_root, args.previous_manifest,
                        read_csv(roster_path), labels, args.count_per_group)

    pipeline = EdgePipeline(args.project, args.threads)
    if (sha256(pipeline.detector_path) != build['detector_sha256'] or
            sha256(pipeline.recognizer_path) != build['recognizer_sha256']):
        raise ValueError('Use the same detector and recognizer as the gallery build')

    scores = []
    for index, row in enumerate(probes, 1):
        scores.append(score_probe(pipeline, row, labels, gallery))
        if index % 100 == 0:
            print(f'Scored {index}/{len(probes)} images', flush=True)

    evaluation = Evaluation(scores)
    comparison = []
    for label, (min_score, min_gap) in [('calibration_selected', (threshold, gap)), ('app_default', APP_DEFAULT)]:
        metrics = evaluation.metrics(min_score, min_gap)
        correct_rate = metrics['correct'] / metrics['registered']
        product = correct_rate * (1 - metrics['FPIR'])
        comparison.append(dict(rule=label, threshold=min_score, gap=min_gap,
                               correct_rate=correct_rate, product=product, **metrics))

    args.output.mkdir(parents=True, exist_ok=True)
    write_csv(args.output / 'probe_scores.csv', scores)
    write_csv(args.output / 'fixed_rule_comparison.csv', comparison)
    report = dict(gallery_sha256=gallery_hash, gallery_size=len(labels),
                  test_manifest_sha256=sha256(args.manifest), calibration_rule_sha256=sha256(args.rule),
                  previous_manifest_sha256=sha256(args.previous_manifest), rules=comparison)
    (args.output / 'fixed_rule_report.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
