package com.arm.aichat.internal

/**
 * Runs image understanding with the locally downloaded Qwen3-VL Abliterated model.
 * The caller keeps the main text model loaded while vision inference runs; this requires substantial device RAM.
 */
object VisionBridge {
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
