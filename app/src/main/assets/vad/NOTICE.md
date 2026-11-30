# 本地人声检测资源

`ten-vad.onnx` 为 sherpa-onnx 提供的 TEN-VAD 适配版（不能替换为 TEN 仓库中的原始 ONNX）。

- 下载：https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/ten-vad.onnx
- 官方使用说明：https://k2-fsa.github.io/sherpa/onnx/vad/ten-vad.html
- 文件大小：332211 字节
- SHA-256：`718cb7eef47e3cf5ddbe7e967a7503f46b8b469c0706872f494dfa921b486206`
- 原模型：https://github.com/TEN-framework/ten-vad
- 推理封装：https://github.com/k2-fsa/sherpa-onnx/blob/master/sherpa-onnx/kotlin-api/Vad.kt

TEN 的许可证含 Apache 2.0 及额外使用条件，不能标注为“仅 Apache 2.0”；完整原文见 `TEN-LICENSE`，派生代码通知见 `TEN-NOTICES`。sherpa-onnx 的许可证见 `SHERPA-LICENSE`。本应用只将模型用于应用内本地人声判断，不提供模型托管或面向第三方的 VAD 服务。

音频以 16 kHz 单声道处理，连续缓存为 256 样本（16 ms）窗口，概率阈值 0.5；与现有静音判停、可选 Smart Turn 配合。模型输出不是语音内容、说话人身份或发音分数，也不提供回声消除。
