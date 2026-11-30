package com.eloise.app.core.provider

/** Pinned publisher revisions and SHA-256 digests, retrieved 2026-11-19. */
object ModelPackSources {
    val kokoro = listOf(
        ModelPackArtifact("LICENSE", "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/LICENSE", "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30", 11358L),
        ModelPackArtifact("lexicon-gb-en.txt", "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/lexicon-gb-en.txt", "c4cbb37316f62210dff52718a7afcaae24f50c032cc75ab47ae67b831d1049e7", 6366635L),
        ModelPackArtifact("lexicon-us-en.txt", "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/lexicon-us-en.txt", "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14", 5956885L),
        ModelPackArtifact("model.int8.onnx", "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/model.int8.onnx", "75635ea3b85a32d00094dcdd61a258aba87c160f7c264c304a7b3ae9d734195e", 114202993L),
        ModelPackArtifact("tokens.txt", "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/tokens.txt", "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425", 687L),
        ModelPackArtifact("voices.bin", "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/voices.bin", "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29", 28200960L),
    )
    val zipformer = listOf(
        ModelPackArtifact("decoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/672fbf1b30579d6585301139bb363f42a0ad4a24/decoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "98da299f471e38bb4e1a8df579b8cc9122d6039576a77e357b3c60f17dd83b02", 1307236L),
        ModelPackArtifact("encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/672fbf1b30579d6585301139bb363f42a0ad4a24/encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "563fde436d16cf7607cf408cd6b30909819d03162652ef389c2450ced3f45ac1", 71083163L),
        ModelPackArtifact("joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/672fbf1b30579d6585301139bb363f42a0ad4a24/joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "d944208d660d67c8d72cd2acaeac971fa5ceb8c80e76c1968148846fedd6e297", 259335L),
        ModelPackArtifact("tokens.txt", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/672fbf1b30579d6585301139bb363f42a0ad4a24/tokens.txt", "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb", 5048L),
    )
    val phoneme = listOf(
        ModelPackArtifact("MODEL", "https://huggingface.co/Alimehdi973/wav2vec2-espeak-onnx-int8/resolve/6d4ca8853c7218ee12c0707b3ccde16310551bc3/MODEL", "e94ec2d49c7c6a15c752262c6a9fabc2319e03e2def6b14f74891f27f352a40d", 121L),
        ModelPackArtifact("README.md", "https://huggingface.co/Alimehdi973/wav2vec2-espeak-onnx-int8/resolve/6d4ca8853c7218ee12c0707b3ccde16310551bc3/README.md", "fb12bbfe24c76a3f187e53bd6b51433e93b30a73880be010a60195a5d0291bed", 2487L),
        ModelPackArtifact("phonemes.onnx", "https://huggingface.co/Alimehdi973/wav2vec2-espeak-onnx-int8/resolve/6d4ca8853c7218ee12c0707b3ccde16310551bc3/phonemes.onnx", "c489e989db885c2c73cce4fa4fe38c4c78e49d17983fd1873a64f252ef18da10", 355431730L),
        ModelPackArtifact("vocab.json", "https://huggingface.co/Alimehdi973/wav2vec2-espeak-onnx-int8/resolve/6d4ca8853c7218ee12c0707b3ccde16310551bc3/vocab.json", "d732ab2456c0c017930001dc9af0b41b3b93d25b2eb9740bf9d925508d7d87d0", 4637L),
    )
}
