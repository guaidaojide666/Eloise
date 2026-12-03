# Eloise

原生 Android 英语练习应用，Kotlin / Jetpack Compose。版本 **0.67.0-chat.1**。

## 聊天体验预览

- 误听之后可以说 “No, I meant…” 再讲一次，角色会优先处理刚澄清的意思。
- 普通聊天从回答开始，短问题默认用一两句口语回应。教学模式给出一个自然表达和一个具体用法。
- 实时聊天点击右上角方形按钮可打断当前回复，随后恢复收音。使用底部按钮结束整场聊天。
- 词书增加每日新词计划、选义、拼写、听写、日期收藏和离线词典详情。

## 功能

- 自由聊天：文字、按住说话与实时语音输入，流式或完整回复，教学模式、语音识别核对和消息释义。
- 角色：Aurora、Eloise、Ikeda、Olivia、Ursula，以及可导入导出的自定义角色；各角色独立保存聊天、历史、通话和记忆。
- 会话管理：搜索、置顶、改名、保存版本、继续历史与带原话引用的可保存摘要；长聊天支持预算内摘要和旧原文召回。
- 语音：Edge TTS、Qwen 和 ElevenLabs 可选；外接服务使用用户自己的凭据。可选本地降噪、声音核对与实验性目标人声提取。
- 学习：A1–C2 每级 24 节口语课；四级、六级、雅思、托福、考研参考词书及自建词表。词汇范围与口语难度分别设置。
- 词书：完整词表浏览、搜索筛选、字母排序和跳转、释义遮挡、独立收藏、词条发音和 FSRS 复习。
- 视觉：静态角色背景、无折射畸变的中性玻璃、窄屏与系统字体缩放。

## 构建

在 Android Studio 中打开仓库，使用其兼容的内置 JDK，并安装 Android SDK 37.1。Gradle Wrapper 已包含。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

macOS / Linux：

```sh
chmod +x gradlew
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。在应用设置中填写自己的 Base URL、API Key 和可选 TTS 凭据；仓库不提供账号或密钥。部分语音能力需要在应用内下载模型。

## 发布内容

本仓库以经过筛选的源码快照维护。保留应用内置角色素材、人设、预设提示词和运行所需资源；不包含私人开发文档、历史开发提交、用户录音、测试截图、设备备份、账号密钥或本机配置。图片已清理 EXIF/XMP 等附带备注，保留原画面。

`app/src/test` 包含 JVM 单元测试及少量合成与派生测试样本。开发用原生设备测试及其录音/截图不在公开快照中。可运行 `python tools/check_repository_secrets.py --tracked` 检查索引；启用提交钩子：

```sh
git config core.hooksPath .githooks
```

## 数据与能力边界

API 请求使用用户选择的服务；语音识别、聊天、摘要或语音合成可能发送相应文字或录音。学习卡、会话和个人配置保存在设备上；备份由用户主动导出。发音分为实验性美音参考，摘要可能遗漏；当前通话为轮流收音。

## 许可证

项目原有 MIT 许可证见 `LICENSE`。第三方代码、字体、词典和模型各自适用其许可证，见 `third_party/`、`app/src/main/assets/licenses/`、`app/src/main/assets/notices/` 和相关资源目录。第三方组件不因项目许可证而改变许可。
