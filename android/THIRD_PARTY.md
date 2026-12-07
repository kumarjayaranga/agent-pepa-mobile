# Open-source parts inside the Agent Pepa app

| Part | What it does in Pepa | License | Source |
|---|---|---|---|
| WebRTC AEC3 (Kotlin/JNI bindings 1.0.3) | Removes her own voice from the mic while she talks, so the owner can cut in | BSD-3-Clause | https://github.com/Enaium/webrtc-aec3-kmp (AEC3 itself: https://webrtc.googlesource.com/src) |
| android-vad, Silero module 2.0.10 | Tells real speech from noise (coughs, claps, doors) before she stops | MIT | https://github.com/gkonovalov/android-vad |
| Silero VAD model (silero_vad.onnx) | The speech detector's model | MIT | https://github.com/snakers4/silero-vad |
| ONNX Runtime for Android 1.22.0 | Runs the Silero model on the phone | MIT | https://github.com/microsoft/onnxruntime |
| Kotlin standard library 2.2.10 | Needed by the two libraries above | Apache-2.0 | https://github.com/JetBrains/kotlin |
| sherpa-onnx 2.0.3 (static ONNX Runtime inside) | Runs the voiceprint model: only the owner's voice can cut her off | Apache-2.0 | https://github.com/k2-fsa/sherpa-onnx |
| 3D-Speaker CAM++ model (speaker.onnx, zh_en advanced) | Turns speech into a voice fingerprint | Apache-2.0 | https://github.com/modelscope/3D-Speaker (via sherpa-onnx speaker-recongition-models release) |
| Vosk + JNA | Offline "Hey Pepa" listening | Apache-2.0 / Apache-2.0 or LGPL-2.1 | https://github.com/alphacep/vosk-api |

The files are staged in `<AndroidBuild>\dl\aecvad`, `dl\voice` and `dl\sherpa`; `build.sh` packs them in.
