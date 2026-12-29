package com.localcore.app.engine

object LlamaNative {
    init {
        System.loadLibrary("localcore_native")
    }

    interface TokenCallback {
        fun onToken(piece: String)
    }

    @JvmStatic
    external fun nativeGetHardwareInfoJson(): String

    @JvmStatic
    external fun nativeLoadLlm(
        modelPath: String,
        mmprojPath: String,
        nCtx: Int,
        nThreads: Int,
        quantizedKv: Boolean,
        pinBigCores: Boolean,
    ): String

    @JvmStatic
    external fun nativeUnloadLlm()

    @JvmStatic
    external fun nativeCancel()

    @JvmStatic
    external fun nativeGenerateChat(
        roles: Array<String>,
        contents: Array<String>,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        repeatPenalty: Float,
        jsonGrammar: Boolean,
        callback: TokenCallback?,
    ): String

    @JvmStatic
    external fun nativeDescribeImage(
        imagePath: String,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        callback: TokenCallback?,
    ): String

    @JvmStatic
    external fun nativeLoadEmbed(
        modelPath: String,
        nThreads: Int,
    ): String

    @JvmStatic
    external fun nativeUnloadEmbed()

    @JvmStatic
    external fun nativeEmbedSingle(text: String): FloatArray?
}
