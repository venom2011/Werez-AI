# Werez AI — Android redesign

## Product direction
Rebuild the Android client around a ChatGPT-style conversation experience. Keep inference local on the device; no account, API key, or remote inference service.

## Confirmed product requirements
- Target device: Nothing Phone (3a), 8 GB RAM.
- Primary text model: `huihui-ai/Qwen2.5-7B-Instruct-abliterated-v2`.
- Use a GGUF quantization compatible with the Android llama.cpp runtime.
- Russian-first interface and responses.
- Chat list/history, new chat, message composer, streaming response, stop generation, copy/share.
- Attach multiple JPG/JPEG/PNG/WEBP images from camera/gallery.
- Attach PDF, DOCX, TXT, MD, JSON and CSV documents; process locally.
- Offline operation after installation; local chat history.
- Keep the installed app plus bundled model within the user's 5 GB limit.

## Architecture proposal
1. **Android UI:** native Android UI with a responsive ChatGPT-like chat screen, navigation drawer/chat list, message bubbles, attachment previews, and bottom composer.
2. **Inference:** existing llama.cpp Android JNI library, wrapped behind a Kotlin repository so UI code is independent of native calls.
3. **Model packaging:** bundle the selected Qwen 2.5 7B Abliterated v2 GGUF in the installable distribution. Verify final APK/package size rather than relying on estimates.
4. **Conversation storage:** local database and app-private files; no cloud sync or account system.
5. **Documents:** extract text locally from supported formats and pass bounded text context to the language model.
6. **Images:** the selected Qwen 2.5 7B text model is not a vision model. Genuine image understanding requires a compatible local vision model/projector. This must be evaluated separately against the strict 5 GB total-size limit and 8 GB RAM budget; do not claim image understanding based on a text-only model.

## Build and verification gates
- Inspect and preserve the existing llama.cpp JNI integration.
- Implement the redesigned UI and local chat persistence.
- Add document import and local text extraction.
- Add image selection, previews and multi-image message handling.
- Integrate a compatible local vision component only after verifying its license, Android support, memory use and total package size.
- Build a release APK/AAB in CI.
- Run Gradle unit/build checks and inspect the produced APK contents and size.
- Do not label a build as final until model loading and an on-device smoke test are verified.

## Current repository observation
The uploaded source archive contains a llama.cpp Android application module and native Android inference library. The current Actions artifact previously produced a small debug APK without the selected bundled model, so it is not the final deliverable.
