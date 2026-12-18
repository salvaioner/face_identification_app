"""Choose cosine threshold and top-two gap on calibration data, then evaluate once on a held-out split."""

import argparse
from collections import defaultdict
import csv
import json
import math
from pathlib import Path
import random

import numpy as np

from edge_reproduction import EdgePipeline, read_gallery, sha256
from faceoslab_experiment import resolve_probe_path


def read_csv(path):
    with path.open(encoding='utf-8-sig', newline='') as stream:
        return list(csv.DictReader(stream))


def write_csv(path, rows):
    with path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def prepare_probes(manifest, root, enrollment):
    hashes = {row['image_sha256'] for row in enrollment if row['chosen']}
    identities, seen, probes, excluded = set(), set(), [], []
    for row in read_csv(manifest):
        group = row['split']
        row['path'] = resolve_probe_path(root, group, row['image'])
        digest = sha256(row['path'])
        if digest != row['sha256'] or digest in seen or row['identity'] in identities:
            raise ValueError(f"Changed or duplicate probe: {row['image']}")
        identities.add(row['identity'])
        seen.add(digest)
        if digest in hashes:
            excluded.append(row['image'])
        else:
            probes.append(row)
    return probes, excluded


def split_probes(probes, seed, fraction):
    groups = defaultdict(list)
    for row in probes:
        groups[row['split'], row['dataset']].append(row)
    rng = random.Random(seed)
    for key, rows in sorted(groups.items()):
        if len(rows) < 2:
            raise ValueError(f'Need at least two independent identities in {key}')
        rows.sort(key=lambda row: row['image'])
        rng.shuffle(rows)
        count = min(len(rows)-1, max(1, round(fraction * len(rows))))
        for index, row in enumerate(rows):
            row['partition'] = 'calibration' if index < count else 'test'


def score_probe(pipeline, row, labels, gallery):
    vector, faces = pipeline.query(row['path'])
    result = {key: row[key] for key in ('partition', 'split', 'dataset', 'image', 'identity')}
    result.update(faces=faces, candidate='', top1='', gap='')
    if vector is not None:
        scores = gallery @ vector
        best, second = np.argsort(-scores, kind='stable')[:2]
        result.update(candidate=labels[best], top1=float(scores[best]), gap=float(scores[best] - scores[second]))
    return result


class Evaluation:
    def __init__(self, rows):
        self.registered = np.array([row['split'] == 'registered' for row in rows])
        self.right = np.array([row['identity'] == row['candidate'] for row in rows]) & self.registered
        self.rejected_before_match = np.array([row['top1'] == '' for row in rows])
        self.scores = np.array([float(row['top1']) if row['top1'] != '' else -np.inf for row in rows])
        self.gaps = np.array([float(row['gap']) if row['gap'] != '' else -np.inf for row in rows])
        self.known_count = int(self.registered.sum())
        self.unknown_count = int((~self.registered).sum())
        if not self.known_count or not self.unknown_count:
            raise ValueError('Both groups must be present in each partition')

    def metrics(self, threshold, gap):
        accepted = (self.scores >= threshold) & (self.gaps >= gap)
        correct = int(np.count_nonzero(accepted & self.right))
        wrong = int(np.count_nonzero(accepted & self.registered & ~self.right))
        false_accept = int(np.count_nonzero(accepted & ~self.registered))
        return dict(registered=self.known_count, unregistered=self.unknown_count, correct=correct,
                    wrong_identity=wrong, rejected_registered=self.known_count-correct-wrong,
                    false_accepts=false_accept, FPIR=false_accept/self.unknown_count,
                    FNIR=(self.known_count-correct)/self.known_count,
                    registered_no_detection=int(np.count_nonzero(self.registered & self.rejected_before_match)),
                    unregistered_no_detection=int(np.count_nonzero(~self.registered & self.rejected_before_match)))

    def select(self, gaps, fpir_limit=None, objective='product'):
        allowance = None if fpir_limit is None else math.floor(fpir_limit * self.unknown_count + 1e-10)
        best_key = None
        for tick in range(1002):
            threshold = tick / 1000
            for gap in gaps:
                m = self.metrics(threshold, gap)
                if allowance is not None and m['false_accepts'] > allowance:
                    continue
                # Numerator of (correct/registered) * (rejected_unknown/unregistered).
                product = m['correct'] * (self.unknown_count - m['false_accepts'])
                merit = product if objective == 'product' else m['correct']
                key = (-merit, m['false_accepts'], m['wrong_identity'], gap, -threshold)
                if best_key is None or key < best_key:
                    best_key = key
                    best = threshold, gap
        return best


def collect_scores(args, scores_path, metadata_path):
    pipeline = EdgePipeline(args.project, args.threads)
    binary, roster = args.build / 'edgeface-fp32.bin', args.build / 'enrollment.csv'
    provenance = json.loads((args.build / 'build_report.json').read_text(encoding='utf-8'))
    for key, path in [('detector_sha256', pipeline.detector_path), ('recognizer_sha256', pipeline.recognizer_path),
                      ('gallery_sha256', binary), ('roster_sha256', roster)]:
        if sha256(path) != provenance[key]:
            raise ValueError(f'Build provenance does not match {path}')
    labels, gallery = read_gallery(binary)
    probes, excluded = prepare_probes(args.manifest, args.test_root, read_csv(roster))
    split_probes(probes, args.seed, args.calibration_fraction)
    rows = [score_probe(pipeline, probe, labels, gallery) for probe in probes]
    write_csv(scores_path, rows)
    metadata = dict(seed=args.seed, calibration_fraction=args.calibration_fraction,
                    manifest_sha256=sha256(args.manifest), gallery_sha256=provenance['gallery_sha256'],
                    excluded_enrollment_duplicates=excluded, scores_sha256=sha256(scores_path))
    metadata_path.write_text(json.dumps(metadata, ensure_ascii=False, indent=2), encoding='utf-8')
    return rows, metadata


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', type=Path, default=Path('FaceOsLab'))
    parser.add_argument('--test-root', type=Path, default=Path('.'))
    parser.add_argument('--manifest', type=Path, default=Path(__file__).with_name('evaluation_manifest.csv'))
    parser.add_argument('--build', type=Path, default=Path('edgeface-build'))
    parser.add_argument('--output', type=Path, default=Path('edgeface-rejection-results'))
    parser.add_argument('--threads', type=int, default=2)
    parser.add_argument('--seed', type=int, default=42)
    parser.add_argument('--calibration-fraction', type=float, default=.40)
    parser.add_argument('--objective', choices=('product', 'correct'), default='product',
                        help='Maximize correct-acceptance rate times unknown rejection rate, or maximize correct recognitions')
    parser.add_argument('--max-fpir', type=float, help='Optional cap on calibration FPIR, e.g. 0.01 for 1%%')
    phase = parser.add_mutually_exclusive_group()
    phase.add_argument('--scores-only', action='store_true', help='Run inference and save scores for later calibration')
    phase.add_argument('--from-scores', action='store_true', help='Calibrate from the saved scores in --output')
    args = parser.parse_args()
    if (not 0 < args.calibration_fraction < 1 or args.threads < 1
            or (args.max_fpir is not None and not 0 <= args.max_fpir <= 1)):
        parser.error('Check calibration fraction, FPIR limit and threads')
    args.output.mkdir(parents=True, exist_ok=True)
    scores_path = args.output / 'probe_scores.csv'
    metadata_path = args.output / 'probe_scores_metadata.json'
    if args.from_scores:
        metadata = json.loads(metadata_path.read_text(encoding='utf-8'))
        if sha256(scores_path) != metadata['scores_sha256']:
            raise ValueError(f'Score file changed since inference: {scores_path}')
        rows = read_csv(scores_path)
    else:
        rows, metadata = collect_scores(args, scores_path, metadata_path)
    if args.scores_only:
        print(f'Saved {len(rows)} scored photos to {scores_path}')
        return
    calibration = Evaluation([row for row in rows if row['partition'] == 'calibration'])
    test = Evaluation([row for row in rows if row['partition'] == 'test'])
    single = calibration.select([0], args.max_fpir, args.objective)
    dual = calibration.select([i/100 for i in range(1, 21)], args.max_fpir, args.objective)
    overall = calibration.select([i/100 for i in range(21)], args.max_fpir, args.objective)
    previous = calibration.select([i/100 for i in range(21)], 0, 'correct')
    report = []
    for rule, (threshold,gap) in [('selected',overall), ('threshold_only',single),
                                 ('threshold_plus_gap',dual), ('previous_zero_fpir',previous),
                                 ('app_default',(.52,.06))]:
        for partition, evaluation in [('calibration',calibration), ('test',test)]:
            metrics = evaluation.metrics(threshold, gap)
            report.append(dict(rule=rule, partition=partition, threshold=threshold, gap=gap,
                               product=metrics['correct']/metrics['registered']*(1-metrics['FPIR']), **metrics))
    write_csv(args.output / 'rule_comparison.csv', report)
    result = dict(chosen_rule='threshold_only' if overall[1] == 0 else 'threshold_plus_gap',
                  threshold=overall[0], gap=overall[1], objective=args.objective, calibration_fpir_limit=args.max_fpir,
                  calibration=calibration.metrics(*overall), test=test.metrics(*overall),
                  threshold_step=.001, gap_step=.01, **metadata)
    (args.output/'selected_rule.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
