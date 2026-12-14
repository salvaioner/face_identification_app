#!/usr/bin/env python3
"""Build a FaceOsLab identity gallery with the app's existing ONNX models."""

import argparse
import hashlib
import json
from pathlib import Path
import tempfile

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps


DETECT_SIZE = 640
FACE_SIZE = 112
EMBEDDING_SIZE = 128
AFFINE = getattr(Image, "Transform", Image).AFFINE
BILINEAR = getattr(Image, "Resampling", Image).BILINEAR
ALIGN_POINTS = np.array([
    [38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366],
    [41.5493, 92.3655], [70.7299, 92.2041],
], dtype=np.float32)
MODEL_HASHES = {
    "yunet.onnx": "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
    "sface-fp32.onnx": "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79",
    "sface-int8.onnx": "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a",
}


def load_model(path, threads):
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            digest.update(chunk)
    if digest.hexdigest() != MODEL_HASHES[path.name]:
        raise ValueError(f"{path.name} differs from the model in the Android project")

    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    options.log_severity_level = 3
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def image_tensor(image, *, bgr=False):
    pixels = np.asarray(image, dtype=np.float32)
    if bgr:
        pixels = pixels[:, :, ::-1]
    return np.ascontiguousarray(pixels.transpose(2, 0, 1)[None])


def intersection_over_union(box, other):
    left, top = np.maximum(box[:2], other[:2])
    right, bottom = np.minimum(box[2:], other[2:])
    intersection = max(0, right - left) * max(0, bottom - top)
    box_area = np.prod(box[2:] - box[:2])
    other_area = np.prod(other[2:] - other[:2])
    return intersection / (box_area + other_area - intersection)


def detect_faces(detector, image, threshold):
    width, height = image.size
    scale = DETECT_SIZE / max(width, height)
    square = image.transform(
        (DETECT_SIZE, DETECT_SIZE), AFFINE, (1 / scale, 0, 0, 0, 1 / scale, 0), BILINEAR,
    )
    names = [output.name for output in detector.get_outputs()]
    tensors = detector.run(names, {detector.get_inputs()[0].name: image_tensor(square, bgr=True)})
    outputs = dict(zip(names, tensors))
    candidates = []

    for stride in (8, 16, 32):
        grid = DETECT_SIZE // stride
        cls = np.clip(outputs[f"cls_{stride}"][0, :, 0], 0, 1)
        obj = np.clip(outputs[f"obj_{stride}"][0, :, 0], 0, 1)
        scores = np.sqrt(cls * obj)
        boxes = outputs[f"bbox_{stride}"][0]
        landmarks = outputs[f"kps_{stride}"][0]
        units = stride / scale

        for index in np.flatnonzero(scores >= threshold):
            row, column = divmod(int(index), grid)
            dx, dy, log_width, log_height = boxes[index]
            center_x = (column + dx) * units
            center_y = (row + dy) * units
            if not (0 <= center_x < width and 0 <= center_y < height):
                continue
            half_width = np.exp(log_width) * units / 2
            half_height = np.exp(log_height) * units / 2
            box = np.array([
                max(0, center_x - half_width), max(0, center_y - half_height),
                min(width, center_x + half_width), min(height, center_y + half_height),
            ])
            if np.any(box[2:] - box[:2] < 12):
                continue
            points = (landmarks[index].reshape(5, 2) + (column, row)) * units
            candidates.append((float(scores[index]), box, points))

    selected = []
    for candidate in sorted(candidates, key=lambda face: face[0], reverse=True):
        if all(intersection_over_union(candidate[1], face[1]) <= 0.30 for face in selected):
            selected.append(candidate)
            if len(selected) == 10:
                break
    return selected


def select_face(faces, image, lfw_centered):
    if not faces:
        raise ValueError("No face detected")
    if len(faces) == 1:
        return faces[0], "single_face"
    if not lfw_centered:
        raise ValueError("Multiple faces detected")

    # LFW's JPEGs are cropped around the labeled face. Only consider boxes covering the crop center.
    center = np.array(image.size) / 2
    central_faces = [face for face in faces if np.all(face[1][:2] <= center)
                     and np.all(center < face[1][2:])]
    if not central_faces:
        raise ValueError("Multiple faces detected with no face at the LFW crop center")
    # The nose landmark is the third point. Prefer the nose closest to the crop center.
    face = min(central_faces, key=lambda candidate: np.linalg.norm(candidate[2][2] - center))
    return face, "lfw_crop_center"


def face_embedding(recognizer, image, points):
    source_mean = points.mean(axis=0)
    target_mean = ALIGN_POINTS.mean(axis=0)
    x, y = (points - source_mean).T
    u, v = (ALIGN_POINTS - target_mean).T
    norm = x @ x + y @ y
    if not np.isfinite(norm) or norm <= 1:
        raise ValueError("Invalid facial landmarks")

    a = (x @ u + y @ v) / norm
    b = (x @ v - y @ u) / norm
    scale_squared = a * a + b * b
    if not np.isfinite(scale_squared) or scale_squared <= 0:
        raise ValueError("Invalid face alignment")

    # Pillow maps output pixels back into the source image.
    inverse = np.array([[a, b], [-b, a]]) / scale_squared
    offset = source_mean - inverse @ target_mean
    transform = np.column_stack((inverse, offset)).ravel().tolist()
    aligned = image.transform((FACE_SIZE, FACE_SIZE), AFFINE, transform, BILINEAR)
    vector = recognizer.run(None, {recognizer.get_inputs()[0].name: image_tensor(aligned)})[0]
    if vector.shape != (1, EMBEDDING_SIZE):
        raise ValueError(f"Unexpected SFace output shape: {vector.shape}")
    vector = vector[0]
    length = np.linalg.norm(vector.astype(np.float64))
    if not np.isfinite(length) or length <= 0:
        raise ValueError("Invalid SFace embedding")
    return (vector / np.float32(length)).tolist()


def write_json(path, result):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = tempfile.NamedTemporaryFile(
        mode="w", encoding="utf-8", dir=path.parent, prefix=".gallery-", delete=False,
    )
    temporary_path = Path(temporary.name)
    try:
        with temporary:
            json.dump(result, temporary, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
            temporary.write("\n")
        temporary_path.replace(path)
    finally:
        try:
            temporary_path.unlink()
        except FileNotFoundError:
            pass


def main():
    script_dir = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--images", type=Path, help="Defaults to the 人脸 folder beside this script")
    parser.add_argument("--models", type=Path,
                        help="Defaults to FaceOsLab/app/src/main/assets/models beside this script")
    parser.add_argument("--output", type=Path,
                        help="Defaults to face_gallery_<precision>.json beside this script")
    parser.add_argument("--precision", choices=("fp32", "int8"), default="fp32")
    parser.add_argument("--threads", type=int, default=2)
    parser.add_argument("--expected-count", type=int, help="Require this many JPEGs when specified")
    parser.add_argument("--detection-threshold", type=float, default=0.65)
    lfw_options = parser.add_mutually_exclusive_group()
    lfw_options.add_argument("--lfw-centered", dest="lfw_centered", action="store_true",
                             help="Select the central detection on LFW crops; on for the default image folder")
    lfw_options.add_argument("--no-lfw-centered", dest="lfw_centered", action="store_false",
                             help="Reject images with multiple detections")
    parser.set_defaults(lfw_centered=None)
    args = parser.parse_args()
    use_default_images = args.images is None
    args.images = args.images or script_dir / "人脸"
    args.models = args.models or script_dir / "FaceOsLab/app/src/main/assets/models"
    args.output = args.output or script_dir / f"face_gallery_{args.precision}.json"
    if args.lfw_centered is None:
        args.lfw_centered = use_default_images

    if args.threads < 1 or not 0 < args.detection_threshold <= 1:
        parser.error("Use a positive thread count and a detection threshold in (0, 1]")
    if args.expected_count is not None and args.expected_count < 1:
        parser.error("Expected image count must be positive")
    if not args.images.is_dir():
        parser.error(f"Image folder not found: {args.images}. Use --images to set its path.")
    if args.output.suffix.lower() != ".json":
        parser.error("Use a .json output path")
    images = sorted(path for path in args.images.iterdir()
                    if path.is_file() and path.suffix.lower() in {".jpg", ".jpeg"})
    if not images:
        parser.error(f"No JPEGs found in {args.images}")
    if args.expected_count is not None and len(images) != args.expected_count:
        parser.error(f"Expected {args.expected_count} JPEGs; found {len(images)}")
    if len({path.stem.casefold() for path in images}) != len(images):
        parser.error("Each JPEG must have a unique name without the file extension")

    recognition_model = f"sface-{args.precision}.onnx"
    for filename in ("yunet.onnx", recognition_model):
        if not (args.models / filename).is_file():
            parser.error(f"Model file not found: {args.models / filename}. Use --models to set its folder.")
    detector = load_model(args.models / "yunet.onnx", args.threads)
    recognizer = load_model(args.models / recognition_model, args.threads)
    templates = []
    failures = []
    for index, path in enumerate(images, start=1):
        try:
            with Image.open(path) as file:
                image = ImageOps.exif_transpose(file).convert("RGB")
            faces = detect_faces(detector, image, args.detection_threshold)
            (score, _, points), selection = select_face(faces, image, args.lfw_centered)
            templates.append({"name": path.stem, "image": path.name, "detection_score": score,
                              "face_selection": selection,
                              "embedding": face_embedding(recognizer, image, points)})
        except (OSError, ValueError) as error:
            failures.append({"image": path.name, "reason": str(error)})
        if index % 50 == 0 or index == len(images):
            print(f"{index}/{len(images)} processed, {len(templates)} templates, {len(failures)} rejected", flush=True)

    result = {
        "format": "faceoslab-gallery-v1",
        "precision": args.precision,
        "recognition_model": recognition_model,
        "recognition_model_sha256": MODEL_HASHES[recognition_model],
        "detector_model_sha256": MODEL_HASHES["yunet.onnx"],
        "dimensions": EMBEDDING_SIZE,
        "detection_threshold": args.detection_threshold,
        "lfw_centered": args.lfw_centered,
        "image_count": len(images),
        "template_count": len(templates),
        "templates": templates,
        "failures": failures,
    }
    write_json(args.output, result)
    print(f"Wrote {args.output}")
    if failures:
        print("The gallery is incomplete. Review the failures in the JSON before using it.")
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
