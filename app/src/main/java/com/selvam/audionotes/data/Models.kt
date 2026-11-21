package com.selvam.audionotes.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class WhisperModel(
    val id: String,
    val title: String,
    val fileName: String,
    val sizeMb: Int,
    val note: String,
    val canTranslate: Boolean = true,
) {
    val url: String get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"
}

val MODELS = listOf(
    WhisperModel("tiny", "Tiny", "ggml-tiny-q5_1.bin", 31, "Fastest and coolest, but weak for Tamil."),
    WhisperModel("base", "Base", "ggml-base-q5_1.bin", 57, "Fast. Fine for clear English."),
    WhisperModel("small", "Small (recommended)", "ggml-small-q5_1.bin", 181, "Good balance for Tamil and translation to English."),
    WhisperModel("medium", "Medium", "ggml-medium-q5_0.bin", 514, "Best translation quality. Slower and warmer."),
    WhisperModel(
        "turbo", "Large v3 Turbo", "ggml-large-v3-turbo-q5_0.bin", 547,
        "Most accurate in the ORIGINAL language. Cannot translate to English.",
        canTranslate = false,
    ),
)

fun modelById(id: String): WhisperModel = MODELS.firstOrNull { it.id == id } ?: MODELS[2]

/** Download state for each model id: null = not downloading, 0..1 = progress. */
object ModelManager {
    private lateinit var dir: File
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()
    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()
    private val jobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    fun init(context: Context) {
        dir = File(context.filesDir, "models").apply { mkdirs() }
        refresh()
    }

    fun fileFor(model: WhisperModel) = File(dir, model.fileName)

    fun isInstalled(model: WhisperModel) = fileFor(model).let { it.exists() && it.length() > 1_000_000 }

    private fun refresh() {
        _installed.value = MODELS.filter { isInstalled(it) }.map { it.id }.toSet()
    }

    fun delete(model: WhisperModel) {
        fileFor(model).delete()
        refresh()
    }

    fun cancel(model: WhisperModel) {
        jobs.remove(model.id)?.cancel()
        _progress.update { it - model.id }
    }

    fun download(scope: CoroutineScope, model: WhisperModel) {
        if (jobs[model.id]?.isActive == true) return
        _errors.update { it - model.id }
        _progress.update { it + (model.id to 0f) }
        jobs[model.id] = scope.launch(Dispatchers.IO) {
            val part = File(dir, model.fileName + ".part")
            try {
                var url = URL(model.url)
                var conn: HttpURLConnection? = null
                var redirects = 0
                while (true) {
                    val c = url.openConnection() as HttpURLConnection
                    conn = c
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 20_000
                    c.readTimeout = 30_000
                    c.setRequestProperty("User-Agent", "AudioNotes/1.0")
                    val code = c.responseCode
                    if (code in 300..399 && redirects < 8) {
                        val loc = c.getHeaderField("Location") ?: throw IOException("Bad redirect")
                        url = URL(url, loc)
                        c.disconnect()
                        redirects++
                        continue
                    }
                    if (code != 200) throw IOException("Server returned HTTP $code")
                    break
                }
                val connection = conn!!
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: (model.sizeMb * 1024L * 1024L)
                connection.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L
                        var lastPct = -1
                        while (isActive) {
                            val r = input.read(buf)
                            if (r < 0) break
                            output.write(buf, 0, r)
                            done += r
                            val pct = (done * 1000 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                _progress.update { it + (model.id to (done.toFloat() / total).coerceIn(0f, 1f)) }
                            }
                        }
                    }
                }
                connection.disconnect()
                if (!isActive) {
                    part.delete()
                } else {
                    val target = fileFor(model)
                    target.delete()
                    if (!part.renameTo(target)) throw IOException("Could not save model file")
                }
            } catch (e: Exception) {
                part.delete()
                if (e !is kotlinx.coroutines.CancellationException) {
                    _errors.update { it + (model.id to (e.message ?: "Download failed")) }
                }
            } finally {
                _progress.update { it - model.id }
                jobs.remove(model.id)
                refresh()
            }
        }
    }
}
