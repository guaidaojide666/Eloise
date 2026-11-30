# Native inference dependency

`sherpa-onnx-2.0.1.aar` is the publisher's static-link-ONNX-Runtime Android artifact:

https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/sherpa-onnx-static-link-onnxruntime-2.0.1.aar

SHA-256: `07e042d97f3a6bd5b7fe74d4eef0513dc01a714b16c15a903250095aba43a575`

Project and license: https://github.com/k2-fsa/sherpa-onnx/tree/v2.0.1

The application packages arm64-v8a and x86_64. The static runtime avoids sharing
the Java ONNX Runtime library used by Smart Turn and phoneme inference.
Do not replace this AAR with the dynamically linked variant without checking
native library conflicts and running `LocalModelsDeviceTest` again.

Model publisher URLs, revisions, sizes, and hashes are recorded in
`ModelPackSources.kt` and `ModelPackCatalog`. Kokoro's LICENSE and the phoneme
publisher's model card are downloaded with their corresponding model packs.

Kokoro speaker IDs follow the publisher's mapping:
https://github.com/k2-fsa/sherpa-onnx/blob/master/scripts/kokoro/v1.0/generate_voices_bin.py

3 = af_heart, 16 = am_michael, 21 = bf_emma, 26 = bm_george.
