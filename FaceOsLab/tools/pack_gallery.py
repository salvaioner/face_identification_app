"""Pack the verified server export used by this FaceOsLab edition."""

import argparse
import hashlib
import json
import math
from pathlib import Path
import struct
import tempfile


ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
COUNT = 5749
DIMENSIONS = 128


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def pack(source, output):
    report = json.loads(source.read_text(encoding="utf-8"))
    if (report["format"], report["precision"], report["dimensions"]) != (
        "faceoslab-gallery-v1", "fp32", DIMENSIONS,
    ):
        raise ValueError("Expected a 128-dimensional FaceOsLab FP32 export")
    for filename, field in (("sface-fp32.onnx", "recognition_model_sha256"),
                            ("yunet.onnx", "detector_model_sha256")):
        if sha256(ASSETS / "models" / filename) != report[field]:
            raise ValueError(f"Model SHA-256 mismatch: {filename}")
    rows = report["templates"]
    if len(rows) != COUNT or report["template_count"] != COUNT or report["failures"]:
        raise ValueError(f"This project expects {COUNT} complete gallery templates")

    output.parent.mkdir(parents=True, exist_ok=True)
    labels = set()
    stream = tempfile.NamedTemporaryFile(dir=output.parent, prefix=".gallery-", delete=False)
    temporary = Path(stream.name)
    try:
        with stream:
            stream.write(struct.pack(">4siii", b"FGL1", DIMENSIONS, COUNT, 0))
            for row in rows:
                name = row["name"].encode("utf-8")
                if not name or len(name) > 65535 or name in labels:
                    raise ValueError(f"Invalid or duplicate gallery label: {row['name']}")
                vector = row["embedding"]
                if len(vector) != DIMENSIONS or not math.isclose(
                    sum(value * value for value in vector), 1, abs_tol=1e-4,
                ):
                    raise ValueError(f"Invalid gallery vector: {row['name']}")
                labels.add(name)
                stream.write(struct.pack(">H", len(name)))
                stream.write(name)
                stream.write(struct.pack(f">{DIMENSIONS}f", *vector))
        temporary.replace(output)
    finally:
        try:
            temporary.unlink()
        except FileNotFoundError:
            pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Server's face_gallery_fp32.json")
    parser.add_argument("--output", type=Path, default=ASSETS / "gallery/lfw-fp32.bin")
    args = parser.parse_args()
    pack(args.source, args.output)
    print(f"Packed {COUNT} templates into {args.output}")
