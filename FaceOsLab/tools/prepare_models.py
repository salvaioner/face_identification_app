"""Download pinned upstream models and export the MiniFASNetV2 checkpoint as ONNX."""
import argparse
import hashlib
import importlib.util
from pathlib import Path
import shutil
import tempfile
import urllib.request
from zipfile import ZipFile

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/models"
ZOO = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
PAD = "b6d5f04ad78778917853b25c778acef6d5626d15"
MODELS = {
    "yunet.onnx": (
        "face_detection_yunet/face_detection_yunet_2023mar.onnx",
        "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"),
    "sface-fp32.onnx": (
        "face_recognition_sface/face_recognition_sface_2021dec.onnx",
        "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"),
    "sface-int8.onnx": (
        "face_recognition_sface/face_recognition_sface_2021dec_int8.onnx",
        "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a"),
}
PAD_DIGESTS = {
    "src/model_lib/MiniFASNet.py": "e498c4ec5e1ddfaba62b941a126c19d65aa564999f3309661fe43ee8bf38acd7",
    "resources/anti_spoof_models/2.7_80x80_MiniFASNetV2.pth":
        "a5eb02e1843f19b5386b953cc4c9f011c3f985d0ee2bb9819eea9a142099bec0",
    "LICENSE": "daf94bf1dc9cc5700fe5af2c7c0cbd1836e70d509ed78fd0bebef7432edee6fb",
}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download(url, output, expected=None):
    if output.is_file() and (expected is None or digest(output) == expected):
        return
    temporary = output.with_name(output.name + ".partial")
    request = urllib.request.Request(url, headers={"User-Agent": "FaceOsLab model preparation"})
    try:
        with urllib.request.urlopen(request, timeout=180) as source, temporary.open("wb") as destination:
            shutil.copyfileobj(source, destination)
        if expected is not None and digest(temporary) != expected:
            raise ValueError(f"SHA-256 mismatch: {output.name}")
        temporary.replace(output)
    finally:
        temporary.unlink(missing_ok=True)


def build_pad(archive_path, directory):
    import numpy as np
    import onnx
    import onnxruntime as ort
    import torch

    extracted = []
    with ZipFile(archive_path) as archive:
        for entry, expected in PAD_DIGESTS.items():
            path = directory / Path(entry).name
            path.write_bytes(archive.read(f"Silent-Face-Anti-Spoofing-{PAD}/{entry}"))
            if digest(path) != expected:
                raise ValueError(f"SHA-256 mismatch: {entry}")
            extracted.append(path)
    source, checkpoint, license_file = extracted
    spec = importlib.util.spec_from_file_location("minifas_pinned", source)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    torch.set_num_threads(1)
    model = module.MiniFASNetV2(conv6_kernel=(5, 5))
    weights = torch.load(checkpoint, map_location="cpu", weights_only=True)
    model.load_state_dict({name.removeprefix("module."): value for name, value in weights.items()})
    model.eval()
    input_data = np.random.default_rng(7).integers(0, 256, size=(1, 3, 80, 80)).astype(np.float32)
    input_tensor = torch.from_numpy(input_data)
    test_path = directory / "minifasnetv2.onnx"
    with torch.inference_mode():
        expected = model(input_tensor).numpy()
        torch.onnx.export(model, input_tensor, str(test_path), opset_version=12,
                          input_names=["image"], output_names=["logits"], dynamo=False)
    onnx.checker.check_model(str(test_path))
    session = ort.InferenceSession(str(test_path), providers=["CPUExecutionProvider"])
    actual = session.run(["logits"], {"image": input_data})[0]
    np.testing.assert_allclose(actual, expected, rtol=1e-4, atol=1e-4)
    print(f"MiniFASNetV2 PyTorch vs ONNX max abs error: {np.max(np.abs(actual - expected)):.8f}")
    shutil.copyfile(test_path, ASSETS / test_path.name)
    shutil.copyfile(license_file, ASSETS / "LICENSE-MiniFASNet.txt")


def verify():
    import numpy as np
    import onnxruntime as ort

    contracts = {"yunet.onnx": (640, None), "sface-fp32.onnx": (112, 128),
                 "sface-int8.onnx": (112, 128), "minifasnetv2.onnx": (80, 3)}
    for name, (size, length) in contracts.items():
        if name in MODELS and digest(ASSETS / name) != MODELS[name][1]:
            raise ValueError(f"SHA-256 mismatch: {name}")
        settings = ort.SessionOptions()
        settings.intra_op_num_threads = 1
        settings.log_severity_level = 3
        session = ort.InferenceSession(str(ASSETS / name), settings, providers=["CPUExecutionProvider"])
        input_name = session.get_inputs()[0].name
        data = np.random.default_rng(42).integers(0, 256, size=(1, 3, size, size)).astype(np.float32)
        results = session.run(None, {input_name: data})
        if not all(np.isfinite(result).all() for result in results):
            raise ValueError(f"Non-finite output: {name}")
        if length is None:
            expected = {f"{kind}_{stride}": (1, (size // stride) ** 2, depth)
                        for stride in (8, 16, 32)
                        for kind, depth in (("cls", 1), ("obj", 1), ("bbox", 4), ("kps", 10))}
            assert {node.name: out.shape for node, out in zip(session.get_outputs(), results)} == expected
        else:
            assert len(results) == 1 and results[0].shape == (1, length)
        print(f"{name}: {[x.shape for x in results]} · SHA-256 {digest(ASSETS / name)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pad-archive", type=Path, help="use the pinned official MiniVision ZIP")
    parser.add_argument("--verify-only", action="store_true", help="run contracts using local ONNX files")
    args = parser.parse_args()
    if not args.verify_only:
        ASSETS.mkdir(parents=True, exist_ok=True)
        media = f"https://media.githubusercontent.com/media/opencv/opencv_zoo/{ZOO}/models"
        raw = f"https://raw.githubusercontent.com/opencv/opencv_zoo/{ZOO}/models"
        for name, (upstream, sha) in MODELS.items():
            download(f"{media}/{upstream}", ASSETS / name, sha)
        for folder, name in (("face_detection_yunet", "YuNet"), ("face_recognition_sface", "SFace")):
            download(f"{raw}/{folder}/LICENSE", ASSETS / f"LICENSE-{name}.txt")
        with tempfile.TemporaryDirectory(prefix="face-os-lab-") as temp:
            directory = Path(temp)
            archive = args.pad_archive
            if archive is None:
                archive = directory / "upstream.zip"
                download(f"https://codeload.github.com/minivision-ai/Silent-Face-Anti-Spoofing/zip/{PAD}", archive)
            build_pad(archive, directory)
    verify()


if __name__ == "__main__":
    main()
