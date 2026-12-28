# LocalCore

An open-source, privacy-first, GrapheneOS-native on-device AI Hub and SDK—approximating **Gemini Nano / ML Kit GenAI** capabilities completely offline without Google Play Services or `AICore`.

## Architecture

- **`:sdk` (`com.localcore.sdk`)**: Zero-`INTERNET` AIDL client library for companion apps (**Recorder**, **Journal**, **Notebook**, **Translate**). Exposes Kotlin `Flow` streaming APIs for:
  - Prompt / Chat (with optional JSON GBNF grammar constraints)
  - Turnkey Gemini-Nano-equivalent tasks: `summarize`, `rewrite`, `proofread`, `translate`, `describeImage`
  - Dense L2-normalized `embedTexts` for on-device semantic search & RAG
  - Batch & live microphone `transcribeAudio` / `startLiveTranscription` with timestamps
- **`:app` (`com.localcore.app`)**:
  - **Isolated `:engine` Process:** Runs `llama.cpp` (compiled from source for ARMv9 `DotProd + FP16 + I8MM + BF16`, including `libmtmd` multimodal vision) and `sherpa-onnx` v2.0.4 (Moonshine, Parakeet TDT, SenseVoice, Whisper + Silero VAD).
  - **Stateless Privacy Guarantee:** Prompts, audio, and images stay strictly in RAM during inference and are never logged or persisted by LocalCore.
  - **Access Control:** Auto-trusts apps signed with the shared `localcore-suite` key (`1A:62:61:8F:...`), and supports explicit APK signing certificate SHA-256 pinning with per-capability scopes for third-party FOSS apps.
  - **Verified Model Supply Chain:** Curated catalog entries pin exact SHA-256 hashes, plus local SAF import so Network permission can be revoked after model setup.

## Install with Obtainium

Add this repository as a GitHub source:

https://github.com/twm-dev1/localcore

## AppVerifier

```
com.localcore.app
1A:62:61:8F:6D:68:32:87:C3:CB:F8:41:E8:DE:C8:E5:61:E0:89:66:5D:FE:67:08:73:EF:E8:EB:6A:2D:25:38
```

## Build

Requires Android SDK (`sdk.dir=...` in `local.properties`), NDK 30 (`30.0.16248370`), CMake `3.31.6`, and JDK 21.

```bash
./scripts/setup_deps.sh
./gradlew :sdk:testDebugUnitTest :app:testDebugUnitTest :app:assembleRelease
```
