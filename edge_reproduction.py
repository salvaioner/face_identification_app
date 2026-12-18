"""Shared EdgeFace inference and template format for this experiment."""

import hashlib
from pathlib import Path
import struct

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

from faceoslab_experiment import load_project
from faceoslab_model_comparison import scrfd_detector


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


class EdgePipeline:
    def __init__(self, project, threads):
        self.builder, assets = load_project(project)
        self.detector_path = assets / 'models/scrfd-500m-kps.onnx'
        self.recognizer_path = assets / 'models/edgeface-fp32.onnx'
        self.detect = scrfd_detector(self.detector_path, self.builder, threads)
        options = ort.SessionOptions()
        options.intra_op_num_threads = threads
        options.inter_op_num_threads = 1
        self.session = ort.InferenceSession(str(self.recognizer_path), options, providers=['CPUExecutionProvider'])
        self.input_name = self.session.get_inputs()[0].name

    @staticmethod
    def image(path, *, limit=False):
        with Image.open(path) as source:
            image = ImageOps.exif_transpose(source).convert('RGB')
        if limit and max(image.size) > 1600:
            sample = 1
            while max(image.size) // sample > 1600:
                sample *= 2
            image = image.resize(tuple(max(1, size // sample) for size in image.size),
                                 getattr(Image, 'Resampling', Image).BILINEAR)
        return image

    def feature(self, image, points):
        center = points.mean(axis=0)
        target = self.builder.ALIGN_POINTS.mean(axis=0)
        x, y = (points - center).T
        u, v = (self.builder.ALIGN_POINTS - target).T
        norm = x @ x + y @ y
        if not np.isfinite(norm) or norm <= 1:
            raise ValueError('Invalid landmarks')
        a, b = (x @ u + y @ v) / norm, (x @ v - y @ u) / norm
        denominator = a * a + b * b
        if not np.isfinite(denominator) or denominator <= 0:
            raise ValueError('Invalid alignment')
        inverse = np.array([[a, b], [-b, a]]) / denominator
        affine = np.column_stack((inverse, center - inverse @ target)).ravel()
        face = image.transform((112, 112), self.builder.AFFINE, tuple(affine), self.builder.BILINEAR)
        tensor = self.builder.image_tensor(face) / 127.5 - 1.0
        vector = self.session.run(None, {self.input_name: tensor})[0][0]
        norm = np.linalg.norm(vector)
        if vector.shape != (512,) or not np.isfinite(norm) or norm <= 0:
            raise ValueError('Invalid EdgeFace embedding')
        return vector / norm

    def enroll(self, path):
        image = self.image(path)
        (_, _, points), _ = self.builder.select_face(self.detect(image), image, True)
        return self.feature(image, points)

    def query(self, path):
        image = self.image(path, limit=True)
        faces = self.detect(image)
        if not faces:
            return None, 0
        _, _, points = max(faces, key=lambda face: np.prod(face[1][2:] - face[1][:2]))
        return self.feature(image, points), len(faces)


def write_gallery(path, rows):
    with path.open('wb') as stream:
        stream.write(struct.pack('>4siii', b'FGL1', 512, len(rows), 0))
        for label, vector in rows:
            name = label.encode('utf-8')
            stream.write(struct.pack('>H', len(name)))
            stream.write(name)
            stream.write(vector.astype('>f4').tobytes())


def read_gallery(path):
    labels, vectors = [], []
    with path.open('rb') as stream:
        magic, dims, count, flags = struct.unpack('>4siii', stream.read(16))
        if magic != b'FGL1' or dims != 512 or count < 2 or flags:
            raise ValueError('Invalid EdgeFace gallery header')
        for _ in range(count):
            length, = struct.unpack('>H', stream.read(2))
            labels.append(stream.read(length).decode('utf-8'))
            vectors.append(np.frombuffer(stream.read(dims*4), dtype='>f4', count=dims))
        if stream.read(1) or len(set(labels)) != count:
            raise ValueError('Invalid EdgeFace gallery records')
    matrix = np.asarray(vectors, np.float32)
    if not np.isfinite(matrix).all() or not np.allclose(np.linalg.norm(matrix, axis=1), 1, atol=1e-4):
        raise ValueError('Invalid vectors in gallery')
    return labels, matrix
