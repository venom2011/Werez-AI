package com.arm.aichat.internal

/**
 * Runs image understanding with the bundled Qwen2.5-VL model.
 * The caller unloads the text model first to keep peak RAM usage manageable.
 */
internal object VisionBridge {
    init {
        System.loadLibrary("ai-chat")
    }

    external fun analyzeImage(
        visionModelPath: String,
        mmprojPath: String,
        imagePath: String,
        prompt: String
    ): String
}
