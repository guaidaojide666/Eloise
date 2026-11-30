# edge-tts protocol component

`EdgeToken.kt` is a Kotlin adaptation of the edge-tts 7.3.1 token algorithm, licensed under LGPL-3.0-only. Original Python sources (`drm.py`, `constants.py`), the upstream license and GPL text accompany this directory. Upstream: https://github.com/rany2/edge-tts ; package version: https://pypi.org/project/edge-tts/7.3.1/

Changes: native Kotlin arithmetic and byte buffers; a straightforward SHA round loop replaces Python's unrolled implementation. Fixed-time vectors are compared against 7.3.1. The Android transport and PCM decoder are implemented separately; Python is not embedded in the APK.

Corresponding modified source is `app/src/main/java/com/eloise/app/core/provider/EdgeToken.kt`. The full project source and Gradle build allow replacing that component and rebuilding/relinking the application. Modification and reverse engineering for debugging changes to this LGPL component are permitted. APK notices include the LGPL and GPL texts. This source distribution is provided alongside the APK in the project workspace.

The service is the online Edge Read Aloud endpoint, not an Azure Speech SDK or a paid service guarantee. Speech text goes to Microsoft's endpoint; DeepSeek API keys are not sent there. Voice inventory was retrieved on 2026-11-21 and contains 318 voices.
