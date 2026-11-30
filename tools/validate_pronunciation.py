"""Compare publisher PyTorch and quantized ONNX on a real, held-out learner recording.

Also generates small fixtures used by Android instrumentation tests. Supply the
SpeechOcean762 test row as learner.json and its decoded PCM16 audio as learner.wav.
"""
import argparse
import importlib.util
import json
from pathlib import Path
import shutil
import wave
import joblib
import numpy as np
import onnxruntime as ort
import torch
import whisper
from safetensors.torch import load_file


def validate(source, assets, fixtures):
    spec = importlib.util.spec_from_file_location("publisher", source / "modeling_whisper_phoneme.py")
    p = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(p)
    torch.set_num_threads(4)
    config = json.loads((source / "config.json").read_text())
    model = p.WhisperPhonemeModel(**config).eval()
    model.load_state_dict(load_file(source / "model.safetensors"))
    model.regressor = joblib.load(source / "gop_regressor.joblib")
    row = json.loads((source / "learner.json").read_text(encoding="utf-8-sig"))
    with wave.open(str(source / "learner.wav")) as wav:
        assert wav.getframerate() == 16000 and wav.getnchannels() == 1 and wav.getsampwidth() == 2
        audio = np.frombuffer(wav.readframes(wav.getnframes()), np.int16).astype(np.float32) / 32768
    phones = [phone for word in row["words"] for phone in word["phones"]]
    reference_scores = model.score_utterance(audio, phones)
    mel = whisper.log_mel_spectrogram(whisper.pad_or_trim(torch.from_numpy(audio))).unsqueeze(0)
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    session = ort.InferenceSession(str(assets / "encoder-int8.onnx"), options)
    logits = torch.from_numpy(session.run(None, {"mel": mel.numpy()})[0])

    class Proxy:
        blank_id = config["blank_id"]
        max_frames = config["n_audio_ctx"]
        def eval(self): pass
        def __call__(self, _): return logits

    def score(target_phones):
        rows = p.WhisperPhonemeModel.forced_align_and_gop(Proxy(), mel,
                    [config["vocab"].index(phone) for phone in target_phones], len(audio) / 16000)
        predictions = np.clip(model.regressor.predict(p.features_to_matrix(rows, config["output_dim"])), 0, 2)
        return rows, predictions

    spans, predictions = score(phones)
    error = np.abs(predictions - [np.clip(r["score"], 0, 2) for r in reference_scores]) * 50
    # Catch severe score drift introduced by conversion/quantization before shipping.
    assert error.mean() <= 8, error
    # Wrong reference is intentionally unrelated; it must not receive the original score.
    lexicon = {}
    for line in (assets / "cmudict.dict").read_text().splitlines():
        columns = line.split("#")[0].split()
        if len(columns) > 1 and "(" not in columns[0]:
            lexicon[columns[0]] = [phone[:-1] + "0" if phone[-1:] in ["1", "2"] else phone for phone in columns[1:]]
    wrong_text = "The weather is beautiful and I love coffee"
    _, wrong = score([ph for word in wrong_text.lower().split() for ph in lexicon[word]])
    app_phones = [ph for word in row["text"].lower().split() for ph in lexicon[word]]
    app_spans, app_predictions = score(app_phones)
    fixture = dict(reference=row["text"], phones=app_phones,
                   starts=[s["start"] * 20 for s in app_spans], ends=[s["end"] * 20 for s in app_spans],
                   scores=[int(np.floor(s * 50 + .5)) for s in app_predictions])
    fixtures.mkdir(parents=True, exist_ok=True)
    (fixtures / "pronunciation-fixture.json").write_text(json.dumps(fixture))
    logits.numpy().astype("<f4").tofile(fixtures / "pronunciation-logits.bin")
    mel.numpy().astype("<f4").tofile(fixtures / "pronunciation-mel.bin")
    shutil.copyfile(source / "learner.wav", fixtures / "pronunciation-learner.wav")
    report = dict(reference=row["text"], durationSeconds=len(audio) / 16000,
                  humanUtteranceAccuracy=row["accuracy"],
                  pytorchAccuracy=np.mean([np.clip(s["score"], 0, 2) for s in reference_scores]) * 50,
                  onnxAccuracy=float(predictions.mean() * 50), wrongReferenceAccuracy=float(wrong.mean() * 50),
                  appCmuReferenceAccuracy=float(app_predictions.mean() * 50),
                  phoneMeanAbsoluteQuantizationError=float(error.mean()), phoneMaxQuantizationError=float(error.max()),
                  phoneCount=len(phones))
    assert report["onnxAccuracy"] > report["wrongReferenceAccuracy"] + 10, report
    print(json.dumps(report, indent=2))
    (fixtures / "pronunciation-validation.json").write_text(json.dumps(report, indent=2))


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--source", type=Path, required=True)
    args.add_argument("--assets", type=Path, default=Path("app/src/main/assets/pronunciation"))
    args.add_argument("--fixtures", type=Path, default=Path("app/src/androidTest/assets"))
    options = args.parse_args()
    validate(options.source, options.assets, options.fixtures)
