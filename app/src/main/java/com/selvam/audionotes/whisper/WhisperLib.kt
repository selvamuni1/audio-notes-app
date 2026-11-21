package com.selvam.audionotes.whisper

/** Receives callbacks from native whisper.cpp while transcribing. Called on the worker thread. */
interface WhisperCallback {
    fun onProgress(progress: Int)
    fun onSegment(startMs: Long, endMs: Long, text: ByteArray)
}

/** Thin JNI wrapper around whisper.cpp (see app/src/main/cpp/whisper_jni.cpp). */
object WhisperLib {
    init {
        System.loadLibrary("audionotes")
    }

    /** Returns a native context pointer, or 0 if the model could not be loaded. */
    external fun initContext(modelPath: String): Long
    external fun freeContext(ptr: Long)
    external fun requestAbort()

    /**
     * Transcribes a raw PCM file (16 kHz, mono, 16-bit LE).
     * @param language "auto" or a whisper language code like "ta", "en", "hi".
     * @param translate true = output English text whatever the spoken language.
     * @return 0 = ok, -1 = bad input, -2 = cancelled, other = whisper error.
     */
    external fun transcribePcmFile(
        ptr: Long,
        pcmPath: String,
        language: String,
        translate: Boolean,
        threads: Int,
        prompt: String?,
        callback: WhisperCallback,
    ): Int

    external fun segmentCount(ptr: Long): Int
    external fun segmentText(ptr: Long, index: Int): ByteArray
    external fun segmentStartMs(ptr: Long, index: Int): Long
    external fun segmentEndMs(ptr: Long, index: Int): Long
    external fun detectedLanguage(ptr: Long): String

    external fun languageCount(): Int
    external fun languageCode(index: Int): String
    external fun languageName(index: Int): String
    external fun systemInfo(): String

    /** All languages whisper knows, as (code, English name). */
    val languages: List<Pair<String, String>> by lazy {
        (0 until languageCount()).map { i ->
            languageCode(i) to languageName(i).replaceFirstChar { it.uppercase() }
        }
    }

    fun languageDisplayName(code: String): String =
        if (code.isBlank() || code == "auto") "Auto detect"
        else languages.firstOrNull { it.first == code }?.second ?: code
}
