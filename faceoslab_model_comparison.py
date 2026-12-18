"""Compare detector/recognizer replacements on the frozen FaceOsLab test set."""

import argparse
import hashlib
import json
from pathlib import Path
import sys
import time

import numpy as np
from PIL import Image, ImageOps

from faceoslab_experiment import describe, load_project, read_gallery, read_probes, recognize_probes


def timing(values):
    return {key: float(np.percentile(values, percentile)) for key, percentile in (('p50', 50), ('p95', 95))}


def scrfd_detector(model_path, builder, threads):
    import onnxruntime as ort

    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(str(model_path), sess_options=options, providers=['CPUExecutionProvider'])
    input_name = session.get_inputs()[0].name
    strides = (8, 16, 32)
    size = 640
    anchors = []
    for stride in strides:
        grid = size // stride
        y, x = np.indices((grid, grid), dtype=np.float32)
        anchors.append(np.repeat(np.stack((x.ravel(), y.ravel()), axis=1) * stride, 2, axis=0))
    if len(session.get_outputs()) != 9:
        raise ValueError('Use SCRFD-500M-KPS det_500m.onnx from the InsightFace buffalo_sc pack')

    def detect(image):
        scale = size / max(image.size)
        canvas = image.transform((size, size), builder.AFFINE,
                                 (1 / scale, 0, 0, 0, 1 / scale, 0), builder.BILINEAR)
        tensor = (builder.image_tensor(canvas) - 127.5) / 128.0
        outputs = session.run(None, {input_name: tensor})
        candidates = []
        for level, (stride, centers) in enumerate(zip(strides, anchors)):
            scores = outputs[level].reshape(-1)
            distances = outputs[level + 3].reshape(-1, 4)
            offsets = outputs[level + 6].reshape(-1, 5, 2)
            if not len(scores) == len(distances) == len(offsets) == len(centers):
                raise ValueError('Unexpected SCRFD output geometry')
            indices = np.flatnonzero(scores >= 0.65)
            centers = centers[indices]
            boxes = np.tile(centers, (1, 2)) + distances[indices] * (-stride, -stride, stride, stride)
            boxes /= scale
            boxes[:, (0, 2)] = boxes[:, (0, 2)].clip(0, image.width)
            boxes[:, (1, 3)] = boxes[:, (1, 3)].clip(0, image.height)
            points = (centers[:, None, :] + offsets[indices] * stride) / scale
            candidates.extend((float(scores[index]), box, keypoints)
                              for index, box, keypoints in zip(indices, boxes, points)
                              if np.all(box[2:] - box[:2] >= 12))
        selected = []
        for candidate in sorted(candidates, key=lambda face: face[0], reverse=True):
            if all(builder.intersection_over_union(candidate[1], face[1]) <= .30 for face in selected):
                selected.append(candidate)
                if len(selected) == 10:
                    break
        return selected

    return detect


def compare_detectors(probes, detect, embed, gallery, labels, scrfd_path, builder, threads):
    report = {}
    for name, function in [('YuNet', detect), ('SCRFD-500M-KPS', scrfd_detector(scrfd_path, builder, threads))]:
        next(recognize_probes(probes[:1], function, embed, gallery, labels))
        samples = list(recognize_probes(probes, function, embed, gallery, labels))
        report[name] = dict(one_face=sum(s['faces'] == 1 for s in samples),
                            no_face=sum(s['faces'] == 0 for s in samples),
                            multiple_faces=sum(s['faces'] > 1 for s in samples),
                            detection_ms=timing([s['det_ms'] for s in samples]),
                            fixed_sface_policy=describe(samples)[-1])
    report['SCRFD-500M-KPS']['file_bytes'] = scrfd_path.stat().st_size
    return report


def edgeface_encoder(repo, checkpoint, builder, threads):
    repo = repo.resolve()
    for relative in ('hubconf.py', 'backbones/__init__.py', 'backbones/timmfr.py'):
        if not (repo / relative).is_file():
            raise FileNotFoundError(f'Incomplete EdgeFace checkout: {repo / relative}. '
                                    'Clone the official EdgeFace repository and set --edgeface-repo.')
    if not checkpoint.is_file():
        raise FileNotFoundError(f'EdgeFace checkpoint not found: {checkpoint}')

    import torch

    torch.set_num_threads(threads)
    # Older Torch Hub versions may not expose the repository's sibling modules.
    repo_path = str(repo)
    sys.path.insert(0, repo_path)
    try:
        model = torch.hub.load(repo_path, 'edgeface_xxs', source='local', pretrained=False)
    finally:
        sys.path.remove(repo_path)
    model.load_state_dict(torch.load(checkpoint, map_location='cpu', weights_only=True))
    model.eval()

    def encode(image, points):
        center = points.mean(axis=0)
        target_center = builder.ALIGN_POINTS.mean(axis=0)
        x, y = (points - center).T
        u, v = (builder.ALIGN_POINTS - target_center).T
        norm = x @ x + y @ y
        if not np.isfinite(norm) or norm <= 1:
            raise ValueError('Invalid alignment landmarks')
        a, b = (x @ u + y @ v) / norm, (x @ v - y @ u) / norm
        denominator = a * a + b * b
        if not np.isfinite(denominator) or denominator <= 0:
            raise ValueError('Invalid face alignment')
        inverse = np.array([[a, b], [-b, a]]) / denominator
        offset = center - inverse @ target_center
        transform = np.column_stack((inverse, offset)).ravel().tolist()
        face = image.transform((112, 112), builder.AFFINE, transform, builder.BILINEAR)
        tensor = torch.from_numpy(builder.image_tensor(face) / 127.5 - 1.0)
        with torch.inference_mode():
            vector = model(tensor).cpu().numpy().reshape(-1)
        norm = np.linalg.norm(vector)
        if not np.isfinite(norm) or norm == 0:
            raise ValueError('Invalid EdgeFace vector')
        return vector / norm

    return encode


def compare_recognizers(probes, detector, builder, detect, models, root, repo, checkpoint, threads, int8):
    encoders = []
    for precision in ('fp32', 'int8') if int8 else ('fp32',):
        path = models / f'sface-{precision}.onnx'
        session = builder.load_model(path, threads)
        encoders.append((f'SFace {precision.upper()}',
                         lambda im, points, session=session: builder.face_embedding(session, im, points), path))
    if repo:
        encoders.append(('EdgeFace-XXS', edgeface_encoder(repo, checkpoint, builder, threads), checkpoint))

    enrollment = []
    for item in probes:
        if item['split'] != 'registered':
            continue
        identity_folder = Path(item['original']).parts[0]
        path = root / identity_folder / item['enrollment_file']
        if not path.is_file():
            path = root / Path(item['image']).name
        if hashlib.sha256(path.read_bytes()).hexdigest() != item['enrollment_sha256']:
            raise ValueError(f'Enrollment image differs from the reference: {path}')
        with Image.open(path) as source:
            image = ImageOps.exif_transpose(source).convert('RGB')
        (_, _, points), _ = builder.select_face(builder.detect_faces(detector, image, .65), image, True)
        enrollment.append((item['identity'], image, points))

    report = {}
    labels = [label for label, _, _ in enrollment]
    for name, encoder, path in encoders:
        gallery = np.asarray([encoder(image, points) for _, image, points in enrollment], dtype=np.float32)
        next(recognize_probes(probes[:1], detect, encoder, gallery, labels))
        probes_scored = list(recognize_probes(probes, detect, encoder, gallery, labels))
        registered = [sample for sample in probes_scored if sample['split'] == 'registered' and sample['status'] == 'scored']
        latencies = [sample['embedding_ms'] for sample in probes_scored if 'embedding_ms' in sample]
        report[name] = dict(file_bytes=path.stat().st_size, gallery_count=len(labels),
                            registered_total=len(labels), registered_scored=len(registered),
                            registered_rank1=sum(s['top_identity'] == s['identity'] for s in registered),
                            embedding_ms=timing(latencies))
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', type=Path, default=Path('FaceOsLab'))
    parser.add_argument('--test-root', type=Path, default=Path('.'))
    parser.add_argument('--manifest', type=Path, default=Path(__file__).resolve().with_name('evaluation_manifest.csv'))
    parser.add_argument('--output', type=Path, default=Path('model-comparison.json'))
    parser.add_argument('--threads', type=int, default=2)
    parser.add_argument('--scrfd', type=Path)
    parser.add_argument('--edgeface-repo', type=Path)
    parser.add_argument('--edgeface-weights', type=Path)
    parser.add_argument('--enrollment-root', type=Path)
    parser.add_argument('--compare-int8', action='store_true')
    args = parser.parse_args()
    if args.threads < 1:
        parser.error('--threads must be positive')
    if bool(args.edgeface_repo) != bool(args.edgeface_weights):
        parser.error('Use both --edgeface-repo and --edgeface-weights')
    compare_embeddings = args.edgeface_repo or args.compare_int8
    if compare_embeddings and not args.enrollment_root:
        parser.error('Recognition comparison requires --enrollment-root')
    if not args.scrfd and not compare_embeddings:
        parser.error('Choose --scrfd, --edgeface-repo with --edgeface-weights, or --compare-int8')

    builder, assets = load_project(args.project)
    models = assets / 'models'
    labels, gallery, _ = read_gallery(assets / 'gallery/lfw-fp32.bin')
    probes = read_probes(args.manifest, args.test_root, labels)
    detector = builder.load_model(models / 'yunet.onnx', args.threads)
    recognizer = builder.load_model(models / 'sface-fp32.onnx', args.threads)

    def detect(image):
        return builder.detect_faces(detector, image, 0.65)

    def embed(image, points):
        return builder.face_embedding(recognizer, image, points)

    result = {'ort_threads': args.threads}
    if args.scrfd:
        result['detectors'] = compare_detectors(probes, detect, embed, gallery, labels, args.scrfd, builder, args.threads)
        result['detectors']['YuNet']['file_bytes'] = (models / 'yunet.onnx').stat().st_size
    if compare_embeddings:
        result['recognizers'] = compare_recognizers(probes, detector, builder, detect, models, args.enrollment_root,
                                                   args.edgeface_repo, args.edgeface_weights, args.threads, args.compare_int8)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(args.output.resolve())


if __name__ == '__main__':
    main()
