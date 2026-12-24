# Werez AI rewrite — Qwen3-VL Abliterated

Target branch: `rewrite/qwen3-vl-abliterated`

## Fixed model

- Repository: `prithivMLmods/Qwen3-VL-2B-Instruct-abliterated-v1-GGUF`
- Main quant: `Qwen3-VL-2B-Instruct-abliterated-v1.Q4_K_M.gguf` (~1.11 GB)
- Vision projector: `Qwen3-VL-2B-Instruct-abliterated-v1.mmproj-Q8_0.gguf` (~445 MB)
- Runtime: llama.cpp with MTMD support; both files must be local for offline image understanding.
- Model license shown on model card: Apache-2.0.

## Product requirements

1. One local model handles text and image understanding. No remote inference endpoint.
2. Model and projector are bundled into the single APK; target total APK size stays below 5 GB.
3. Preserve local chat history, attachments, and encrypted credential storage.
4. Keep account connections separate from model inference. The model may request a typed tool call; app code validates it and executes it using a provider adapter.
5. Telegram personal account uses MTProto with interactive login (phone/code/2FA). Telegram bot uses Bot API and remains a separate connection.
6. GitHub and Google/Gmail/Drive use provider-specific OAuth/token flows and least-privilege scopes.
7. Credentials stay in Android Keystore-backed storage; never place tokens in prompts, logs, model context, or action journal.
8. Add an action journal, per-provider permissions, confirmation for consequential writes, and a global revoke/disconnect control.
9. Keep local chat available without signing in to a Werez account. Any Werez account sync is optional and must not be required for local inference.
10. Build native libraries for the device ABI(s) actually supported by the phone. The previously reported device ABI was `armeabi-v7a`; arm64-only output is not acceptable for that reported runtime.

## Required implementation phases

- [ ] Replace the old Qwen2.5 model asset/download with the selected Qwen3-VL Q4_K_M asset.
- [ ] Bundle the matching Qwen3-VL mmproj Q8_0 asset and verify both assets in the APK.
- [ ] Replace the two-model flow with a single multimodal inference path; do not keep two copies of the model loaded in RAM.
- [ ] Verify llama.cpp revision supports this Qwen3-VL GGUF + MTMD projector combination.
- [ ] Add a strict typed tool-call protocol and a local tool router. Never execute arbitrary model-generated shell/code.
- [ ] Implement Telegram Bot API adapter and test getMe, sendMessage, getUpdates/webhook mode, and allowed bot-management operations.
- [ ] Implement Telegram personal-account MTProto authorization, session persistence, logout, and permission boundaries.
- [ ] Implement GitHub and Google OAuth/provider adapters; distinguish connected credentials from working features.
- [ ] Add per-action confirmation and revocation tests.
- [ ] Update Android build ABI filters and run CI; verify APK installation and smoke tests on the target device.

## Safety and execution boundaries

- Reading data and drafting messages can be allowed by configured scopes.
- Sending messages, deleting content, changing account settings, publishing code, and other consequential operations require explicit confirmation by default.
- No arbitrary access to private Telegram chats, contacts, files, or third-party accounts without the user's explicit connection and permission.
- The model is not itself an account credential and does not bypass provider APIs or Android permission prompts.

## Current status

This is the rewrite specification on a separate branch. It does not claim that the listed integrations or the new APK are already implemented. The default `main` branch has not been changed.
