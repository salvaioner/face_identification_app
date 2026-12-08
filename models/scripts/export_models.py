import os
import sys
from collections import OrderedDict
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch

ROOT = Path(__file__).resolve().parents[2]
RAW_DIR = ROOT / "models" / "raw"
ONNX_DIR = ROOT / "models" / "onnx"


def maybe_simplify(onnx_path: Path) -> None:
    """Simplify an ONNX graph in-place when onnxsim succeeds, keeping all weights embedded."""
    try:
        import onnxsim

        model = onnx.load(str(onnx_path))
        model_simp, check = onnxsim.simplify(model)
        if check:
            onnx.save(model_simp, str(onnx_path), save_as_external_data=False)
            print(f"  [onnxsim] Simplified: {onnx_path.name}")
        else:
            print(f"  [onnxsim] Check failed, keeping unsimplified: {onnx_path.name}")
    except Exception as exc:
        print(f"  [onnxsim] Skipped ({exc}); keeping original export: {onnx_path.name}")


def ensure_single_file(onnx_path: Path) -> None:
    """Verify no external .data sidecar exists so the .onnx file can be copied directly to Android assets."""
    data_sidecar = Path(str(onnx_path) + ".data")
    if data_sidecar.exists():
        model = onnx.load(str(onnx_path), load_external_data=True)
        onnx.save(model, str(onnx_path), save_as_external_data=False)
        data_sidecar.unlink(missing_ok=True)


def export_edgeface_xxs() -> tuple[torch.nn.Module, torch.Tensor, Path]:
    repo_dir = RAW_DIR / "edgeface"
    ckpt_path = repo_dir / "checkpoints" / "edgeface_xxs.pt"
    out_path = ONNX_DIR / "edgeface_xxs.onnx"

    sys.path.insert(0, str(repo_dir))
    try:
        from backbones import get_model

        model = get_model("edgeface_xxs")
        state_dict = torch.load(str(ckpt_path), map_location="cpu", weights_only=True)
        model.load_state_dict(state_dict)
        model.eval()
    finally:
        if sys.path and sys.path[0] == str(repo_dir):
            sys.path.pop(0)

    dummy = torch.randn(1, 3, 112, 112, dtype=torch.float32)
    torch.onnx.export(
        model,
        dummy,
        str(out_path),
        export_params=True,
        opset_version=17,
        do_constant_folding=True,
        input_names=["input"],
        output_names=["embedding"],
        dynamo=False,
    )
    ensure_single_file(out_path)
    maybe_simplify(out_path)
    return model, dummy, out_path


def export_minifasnet_v2() -> tuple[torch.nn.Module, torch.Tensor, Path]:
    repo_dir = RAW_DIR / "Silent-Face-Anti-Spoofing"
    ckpt_path = repo_dir / "resources" / "anti_spoof_models" / "2.7_80x80_MiniFASNetV2.pth"
    out_path = ONNX_DIR / "minifasnet_v2.onnx"

    sys.path.insert(0, str(repo_dir))
    try:
        from src.model_lib.MiniFASNet import MiniFASNetV2
        from src.utility import get_kernel, parse_model_name

        h_input, w_input, _, _ = parse_model_name(ckpt_path.name)
        kernel_size = get_kernel(h_input, w_input)
        model = MiniFASNetV2(conv6_kernel=kernel_size)

        state_dict = torch.load(str(ckpt_path), map_location="cpu", weights_only=True)
        first_key = next(iter(state_dict))
        if first_key.startswith("module."):
            cleaned = OrderedDict((k[7:], v) for k, v in state_dict.items())
            model.load_state_dict(cleaned)
        else:
            model.load_state_dict(state_dict)
        model.eval()
    finally:
        if sys.path and sys.path[0] == str(repo_dir):
            sys.path.pop(0)

    dummy = torch.randn(1, 3, 80, 80, dtype=torch.float32)
    torch.onnx.export(
        model,
        dummy,
        str(out_path),
        export_params=True,
        opset_version=17,
        do_constant_folding=True,
        input_names=["input"],
        output_names=["logits"],
        dynamo=False,
    )
    ensure_single_file(out_path)
    maybe_simplify(out_path)
    return model, dummy, out_path


def inspect_and_verify(
    name: str,
    onnx_path: Path,
    sample_input: np.ndarray,
    torch_model: torch.nn.Module | None = None,
    torch_dummy: torch.Tensor | None = None,
) -> None:
    print(f"\n=== Verify {name} ({onnx_path.name}) ===")
    size_mb = onnx_path.stat().st_size / (1024 * 1024)
    print(f"  File: {onnx_path} ({onnx_path.stat().st_size} bytes, {size_mb:.2f} MB)")

    onnx_model = onnx.load(str(onnx_path))
    onnx.checker.check_model(onnx_model)
    print("  [onnx.checker] OK")

    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    inputs = sess.get_inputs()
    outputs = sess.get_outputs()
    for inp in inputs:
        print(f"  Input : name={inp.name}, shape={inp.shape}, type={inp.type}")
    for out in outputs:
        print(f"  Output: name={out.name}, shape={out.shape}, type={out.type}")

    ort_outs = sess.run(None, {inputs[0].name: sample_input})
    print(f"  [ORT run] output[0] shape={ort_outs[0].shape}, dtype={ort_outs[0].dtype}")

    if torch_model is not None and torch_dummy is not None:
        with torch.no_grad():
            pt_out = torch_model(torch_dummy).cpu().numpy()
        max_diff = float(np.max(np.abs(pt_out - ort_outs[0])))
        print(f"  [Consistency] max |PyTorch - ORT| = {max_diff:.6e}")
        if max_diff >= 1e-4:
            raise AssertionError(f"{name} max diff {max_diff} >= 1e-4")


def main() -> None:
    torch.manual_seed(42)
    ONNX_DIR.mkdir(parents=True, exist_ok=True)

    det_path = ONNX_DIR / "det_500m.onnx"
    if det_path.exists():
        det_input = np.random.randn(1, 3, 640, 640).astype(np.float32)
        inspect_and_verify("SCRFD-500M-KPS", det_path, det_input)
    else:
        print(f"WARNING: {det_path} not found yet!")

    ef_model, ef_dummy, ef_path = export_edgeface_xxs()
    inspect_and_verify("EdgeFace-XXS", ef_path, ef_dummy.numpy(), ef_model, ef_dummy)

    fa_model, fa_dummy, fa_path = export_minifasnet_v2()
    inspect_and_verify("MiniFASNetV2", fa_path, fa_dummy.numpy(), fa_model, fa_dummy)

    print("\nALL MODELS EXPORTED AND VERIFIED SUCCESSFULLY.")


if __name__ == "__main__":
    main()
