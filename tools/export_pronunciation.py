"""Build Eloise's offline, human-score-trained pronunciation model.

Use the pinned environment in pronunciation-requirements.txt. Fetch and verify
the pinned sources with fetch_pronunciation_sources.ps1 first. This exporter
imports the inspected publisher model definition supplied with --source.
"""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import numpy as np
import joblib
import torch
from onnxruntime.quantization import QuantType, quantize_dynamic
from safetensors.torch import load_file

REVISION = "f40fccda5eda22224e910f13f27dd47ef469a990"


def export(source: Path, output: Path, regressor_only=False):
    output.mkdir(parents=True, exist_ok=True)
    spec = importlib.util.spec_from_file_location("publisher", source / "modeling_whisper_phoneme.py")
    publisher = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(publisher)
    config = json.loads((source / "config.json").read_text())
    if not regressor_only:
        model = publisher.WhisperPhonemeModel(**config).eval()
        model.load_state_dict(load_file(source / "model.safetensors"), strict=True)
        torch.set_num_threads(4)
        mel = torch.zeros(1, 80, 3000)
        raw = source / "encoder-fp32.onnx"
        torch.onnx.export(model, (mel,), raw, input_names=["mel"], output_names=["logits"],
                          opset_version=17, dynamo=False)
        quantize_dynamic(str(raw), str(output / "encoder-int8.onnx"), per_channel=True, reduce_range=True,
                         weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul", "Gemm"])

    # Ship trees as data, avoiding pickle/sklearn/Python in Android.
    regressor = joblib.load(source / "gop_regressor.joblib")
    if regressor.__class__.__name__ != "HistGradientBoostingRegressor":
        raise ValueError(f"Unsupported regressor: {type(regressor)}")
    trees = []
    for predictors in regressor._predictors:
        nodes = predictors[0].nodes
        assert not np.any(nodes["is_categorical"])
        trees.append(dict(left=np.where(nodes["is_leaf"], -1, nodes["left"].astype(np.int64)).tolist(),
                          right=np.where(nodes["is_leaf"], -1, nodes["right"].astype(np.int64)).tolist(),
                          feature=nodes["feature_idx"].tolist(), threshold=nodes["num_threshold"].tolist(),
                          value=nodes["value"].tolist()))
    # HistGradientBoosting stores the learning rate in the leaf values already.
    tree_data = dict(initial=float(regressor._baseline_prediction[0, 0]), learningRate=1.0, trees=trees)
    (output / "regressor.json").write_text(json.dumps(tree_data, separators=(",", ":")))
    # Verify the portable tree evaluation against the original trained regressor.
    features = np.random.default_rng(12).normal(size=(64, 92)).astype(np.float32)
    predicted = np.full(64, tree_data["initial"])
    for tree in trees:
        for row, values in enumerate(features):
            node = 0
            while tree["left"][node] != -1:
                node = tree["left"][node] if values[tree["feature"][node]] <= tree["threshold"][node] else tree["right"][node]
            predicted[row] += tree_data["learningRate"] * tree["value"][node]
    np.testing.assert_allclose(predicted, regressor.predict(features), atol=1e-6)
    for name in ["config.json", "LICENSE", "CMUDICT-LICENSE", "cmudict.dict"]:
        shutil.copyfile(source / name, output / name)
    manifest = dict(model="vb223/whisper-base-en-phoneme-ctc", revision=REVISION,
                    cmudictRevision="74790861f652b15e4ac49015a90074ad62a27690",
                    quantization=dict(type="dynamic per-channel INT8", reduceRange=True, runtime="1.27.0"),
                    scoreScale=[0, 2], aggregate="mean of phoneme scores, linearly rescaled to 0-100",
                    files={p.name: dict(sha256=hashlib.sha256(p.read_bytes()).hexdigest(), size=p.stat().st_size)
                           for p in sorted(output.iterdir()) if p.name != "manifest.json"})
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2))
    print(json.dumps(dict(encoderBytes=(output / "encoder-int8.onnx").stat().st_size,
                         regressorTrees=len(trees), portableTreeMaxError=float(np.max(np.abs(predicted - regressor.predict(features)))))))


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--source", type=Path, required=True)
    args.add_argument("--output", type=Path, default=Path("app/src/main/assets/pronunciation"))
    args.add_argument("--regressor-only", action="store_true", help="Reuse an already exported encoder")
    options = args.parse_args()
    export(options.source, options.output, options.regressor_only)
