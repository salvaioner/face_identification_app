"""Run the FaceOsLab open-set rejection ablation on a frozen test manifest."""

import argparse
import csv
import hashlib
import importlib.util
import json
from pathlib import Path
import struct
import time

import numpy as np
from PIL import Image, ImageOps


RULES = (
    ('旧阈值', 0.363, 0.0),
    ('仅提高阈值', 0.52, 0.0),
    ('旧阈值加分差', 0.363, 0.06),
    ('提高阈值加分差', 0.52, 0.06),
)
FOLDERS = {'registered': ('registered', 'register', '注册人脸'),
           'unregistered': ('unregistered', '未注册人脸')}
EXPECTED_GALLERY = '53126f0321931979ec733f655f7a7bb48e348921cbfc984eefb74453b5d98ef4'


def read_gallery(path):
    raw = path.read_bytes()
    sha = hashlib.sha256(raw).hexdigest()
    if sha != EXPECTED_GALLERY:
        raise ValueError(f'Template gallery differs from the published FaceOsLab experiment: {sha}')
    magic, dimensions, count, reserved = struct.unpack_from('>4siii', raw)
    if (magic, dimensions, count, reserved) != (b'FGL1', 128, 5749, 0):
        raise ValueError('Unexpected FP32 gallery format')
    labels = []
    matrix = np.empty((count, dimensions), np.float32)
    pointer = 16
    for index in range(count):
        length, = struct.unpack_from('>H', raw, pointer)
        pointer += 2
        labels.append(raw[pointer:pointer + length].decode('utf-8'))
        pointer += length
        matrix[index] = np.frombuffer(raw, dtype='>f4', count=dimensions, offset=pointer)
        pointer += dimensions * 4
    if pointer != len(raw) or len(set(labels)) != count or not np.isfinite(matrix).all():
        raise ValueError('Invalid gallery records')
    return labels, matrix, sha


def resolve_probe_path(root, split, value):
    relative = Path(value)
    folders = FOLDERS.get(split, ())
    if len(relative.parts) != 2 or relative.parts[0] not in folders or relative.name == '..':
        raise ValueError(f'Unexpected file path in manifest: {relative}')
    path = root / relative
    if path.is_file():
        return path
    for folder in folders:
        alternate = root / folder / relative.name
        if alternate.is_file():
            return alternate
    raise FileNotFoundError(f'Probe not found under {root}: {relative}. Checked folders: {folders}')


def read_probes(path, root, gallery_labels, expected_per_group=None):
    with path.open(encoding='utf-8-sig', newline='') as file:
        probes = list(csv.DictReader(file))
    gallery_labels = set(gallery_labels)
    identities = set()
    hashes = set()
    counts = dict.fromkeys(FOLDERS, 0)
    for item in probes:
        split = item['split']
        identity = item['identity']
        image = resolve_probe_path(root, split, item['image'])
        digest = hashlib.sha256(image.read_bytes()).hexdigest()
        if digest != item['sha256'] or digest in hashes or identity in identities:
            raise ValueError(f'Duplicate or changed probe: {image}')
        if (identity in gallery_labels) != (split == 'registered'):
            raise ValueError(f'Gallery membership mismatch: {identity}')
        item['path'] = image
        hashes.add(digest)
        identities.add(identity)
        counts[split] += 1
    if not counts['registered'] or counts['registered'] != counts['unregistered']:
        raise ValueError(f'Expected equally sized non-empty probe groups, got {counts}')
    if expected_per_group is not None and counts['registered'] != expected_per_group:
        raise ValueError(f'Expected exactly {expected_per_group} probes in each group, got {counts}')
    return probes


def recognize_probes(probes, detect, embed, gallery, labels):
    for item in probes:
        with Image.open(item['path']) as source:
            image = ImageOps.exif_transpose(source).convert('RGB')
        sample = {key: item[key] for key in ('split', 'image', 'identity')}
        sample['dataset'] = item.get('dataset', '')
        sample['cohort'] = item.get('cohort', '')
        start = time.perf_counter()
        faces = detect(image)
        sample['det_ms'] = (time.perf_counter() - start) * 1000
        sample['faces'] = len(faces)
        sample['status'] = 'no_face' if not faces else 'multiple_faces' if len(faces) > 1 else 'scored'
        if len(faces) == 1:
            start = time.perf_counter()
            try:
                query = np.asarray(embed(image, faces[0][2]), dtype=np.float32)
            except ValueError:
                sample['status'] = 'invalid_embedding'
                yield sample
                continue
            sample['embedding_ms'] = (time.perf_counter() - start) * 1000
            start = time.perf_counter()
            scores = gallery @ query
            rank = np.argsort(-scores, kind='stable')[:2]
            sample['match_ms'] = (time.perf_counter() - start) * 1000
            best, second = rank
            sample['top_identity'] = labels[best]
            sample['top1'] = float(scores[best])
            sample['top2'] = float(scores[second])
            sample['gap'] = float(scores[best] - scores[second])
        yield sample


def describe(samples):
    metrics = []
    registered = sum(sample['split'] == 'registered' for sample in samples)
    unregistered = len(samples) - registered
    for rule, min_score, min_gap in RULES:
        accepted = [sample for sample in samples if sample['status'] == 'scored' and
                    sample['top1'] >= min_score and sample['gap'] >= min_gap]
        correct = sum(s['split'] == 'registered' and s['identity'] == s['top_identity'] for s in accepted)
        wrong = sum(s['split'] == 'registered' and s['identity'] != s['top_identity'] for s in accepted)
        false_accepts = sum(s['split'] == 'unregistered' for s in accepted)
        row = dict(rule=rule, threshold=min_score, min_gap=min_gap, registered_total=registered,
                   unregistered_total=unregistered, registered_correct=correct, registered_wrong=wrong,
                   registered_rejected=registered - correct - wrong, unregistered_false_accepts=false_accepts,
                   unregistered_rejected=unregistered - false_accepts,
                   FPIR=false_accepts / unregistered if unregistered else None,
                   FNIR=(registered - correct) / registered if registered else None)
        for group in FOLDERS:
            row[group + '_unscored'] = sum(s['split'] == group and s['status'] != 'scored' for s in samples)
        metrics.append(row)
    return metrics


def write_csv(path, rows, fields):
    with path.open('w', encoding='utf-8-sig', newline='') as file:
        writer = csv.DictWriter(file, fieldnames=fields)
        writer.writeheader()
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', type=Path, default=Path('FaceOsLab'))
    parser.add_argument('--test-root', type=Path, default=Path('.'))
    parser.add_argument('--manifest', type=Path, default=Path(__file__).resolve().with_name('evaluation_manifest.csv'))
    parser.add_argument('--output', type=Path, default=Path('experiment-results'))
    parser.add_argument('--threads', type=int, default=2)
    parser.add_argument('--expected-per-group', type=int)
    args = parser.parse_args()
    if args.threads < 1:
        parser.error('--threads must be at least 1')
    builder, assets = load_project(args.project)
    models = assets / 'models'
    labels, gallery, gallery_sha = read_gallery(assets / 'gallery/lfw-fp32.bin')
    probes = read_probes(args.manifest, args.test_root, labels, args.expected_per_group)
    detector = builder.load_model(models / 'yunet.onnx', args.threads)
    recognizer = builder.load_model(models / 'sface-fp32.onnx', args.threads)
    # Warm up the same stage functions on one fixed probe before timing the full batch.
    def detect(image):
        return builder.detect_faces(detector, image, 0.65)

    def embed(image, points):
        return builder.face_embedding(recognizer, image, points)

    next(recognize_probes(probes[:1], detect, embed, gallery, labels))
    samples = list(recognize_probes(probes, detect, embed, gallery, labels))
    metrics = describe(samples)
    args.output.mkdir(parents=True, exist_ok=True)
    write_csv(args.output / 'ablation.csv', metrics, list(metrics[0]))
    groups = sorted({(sample['dataset'], sample['cohort']) for sample in samples})
    by_source = []
    for dataset, cohort in groups:
        members = [sample for sample in samples if (sample['dataset'], sample['cohort']) == (dataset, cohort)]
        by_source.extend(dict(dataset=dataset, cohort=cohort, **row) for row in describe(members))
    write_csv(args.output / 'ablation_by_source.csv', by_source, ('dataset', 'cohort', *metrics[0]))
    write_csv(args.output / 'scores.csv', samples,
              ('split', 'image', 'identity', 'dataset', 'cohort', 'status', 'faces', 'det_ms', 'embedding_ms', 'match_ms',
               'top_identity', 'top1', 'top2', 'gap'))
    timing = {}
    for field in ('det_ms', 'embedding_ms', 'match_ms'):
        values = [sample[field] for sample in samples if field in sample]
        if values:
            timing[field] = dict(n=len(values), p50=float(np.percentile(values, 50)),
                                 p95=float(np.percentile(values, 95)))
    metadata = dict(gallery_sha256=gallery_sha, gallery_size=len(labels),
                    manifest_sha256=hashlib.sha256(args.manifest.read_bytes()).hexdigest(),
                    ort_threads=args.threads, detector='YuNet', recognizer='SFace FP32',
                    single_face_only=True, timing=timing)
    (args.output / 'run.json').write_text(json.dumps(metadata, indent=2), encoding='utf-8')
    for row in metrics:
        print(row['rule'], '| 正确识别', f"{row['registered_correct']}/{row['registered_total']}",
              '| 陌生人误接受', f"{row['unregistered_false_accepts']}/{row['unregistered_total']}")
    print('Results:', args.output.resolve())


def load_project(project):
    script = project / 'tools/build_face_gallery.py'
    if not script.is_file():
        raise ValueError(f'FaceOsLab model helper not found: {script}')
    spec = importlib.util.spec_from_file_location('faceoslab_gallery_builder', script)
    builder = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(builder)
    return builder, project / 'app/src/main/assets'


if __name__ == '__main__':
    main()
