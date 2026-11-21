package com.selvam.audionotes.job

import android.content.Context
import android.net.Uri
import com.selvam.audionotes.audio.AudioDecoder
import com.selvam.audionotes.data.ModelManager
import com.selvam.audionotes.data.Segment
import com.selvam.audionotes.data.Transcript
import com.selvam.audionotes.data.TranscriptStore
import com.selvam.audionotes.data.modelById
import com.selvam.audionotes.notes.NotesMaker
import com.selvam.audionotes.whisper.WhisperCallback
import com.selvam.audionotes.whisper.WhisperLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

data class JobRequest(
    val uri: Uri,
    val title: String,
    val toEnglish: Boolean,
    val language: String,
    val modelId: String,
    val threads: Int,
    val makeNotes: Boolean,
)

enum class Phase { IDLE, DECODING, LOADING_MODEL, TRANSCRIBING, NOTES, DONE, FAILED, CANCELLED }

data class JobState(
    val phase: Phase = Phase.IDLE,
    val title: String = "",
    val progress: Float = 0f,
    val status: String = "",
    val liveText: String = "",
    val resultId: String? = null,
    val error: String? = null,
    val startedAt: Long = 0L,
) {
    val running: Boolean get() = phase in setOf(Phase.DECODING, Phase.LOADING_MODEL, Phase.TRANSCRIBING, Phase.NOTES)
}

object JobManager {
    private val _state = MutableStateFlow(JobState())
    val state: StateFlow<JobState> = _state.asStateFlow()

    @Volatile
    private var cancelRequested = false

    fun cancel() {
        cancelRequested = true
        WhisperLib.requestAbort()
    }

    fun clearFinished() {
        if (!_state.value.running) _state.value = JobState()
    }

    /** Runs the whole pipeline. Blocking; call from a background thread. */
    fun run(context: Context, req: JobRequest) {
        cancelRequested = false
        _state.value = JobState(Phase.DECODING, req.title, 0f, "Reading audio…", startedAt = System.currentTimeMillis())
        val pcm = File(context.cacheDir, "job.pcm")
        var ctx = 0L
        var savedId: String? = null
        try {
            val model = modelById(req.modelId)
            if (!ModelManager.isInstalled(model)) throw IOException("Speech model \"${model.title}\" is not downloaded yet. Open Settings to download it.")

            // 1. decode
            val durationMs = AudioDecoder.decodeToPcm16k(
                context, req.uri, pcm,
                onProgress = { p -> _state.update { it.copy(progress = p, status = "Reading audio… ${(p * 100).toInt()}%") } },
                isCancelled = { cancelRequested },
            )
            if (cancelRequested) throw CancellationException()

            // 2. load model
            _state.update { it.copy(phase = Phase.LOADING_MODEL, progress = 0f, status = "Loading ${model.title} model…") }
            ctx = WhisperLib.initContext(ModelManager.fileFor(model).absolutePath)
            if (ctx == 0L) throw IOException("Could not load the speech model. Try deleting and downloading it again.")

            // 3. transcribe
            val translate = req.toEnglish && model.canTranslate
            _state.update {
                it.copy(
                    phase = Phase.TRANSCRIBING, progress = 0f,
                    status = if (translate) "Listening & translating to English…" else "Listening…",
                )
            }
            val live = StringBuilder()
            val rc = WhisperLib.transcribePcmFile(
                ctx, pcm.absolutePath, req.language.ifBlank { "auto" }, translate, req.threads, null,
                object : WhisperCallback {
                    override fun onProgress(progress: Int) {
                        _state.update {
                            it.copy(
                                progress = progress / 100f,
                                status = (if (translate) "Translating to English… " else "Transcribing… ") + "$progress%",
                            )
                        }
                    }

                    override fun onSegment(startMs: Long, endMs: Long, text: ByteArray) {
                        live.append(String(text, Charsets.UTF_8))
                        if (live.length > 4000) live.delete(0, live.length - 3000)
                        val snapshot = live.toString().trim()
                        _state.update { it.copy(liveText = snapshot) }
                    }
                },
            )
            if (rc == -2 || cancelRequested) throw CancellationException()
            if (rc != 0) throw IOException("Transcription failed (code $rc)")

            val segments = (0 until WhisperLib.segmentCount(ctx)).map { i ->
                Segment(
                    WhisperLib.segmentStartMs(ctx, i),
                    WhisperLib.segmentEndMs(ctx, i),
                    String(WhisperLib.segmentText(ctx, i), Charsets.UTF_8).trim(),
                )
            }.filter { it.text.isNotBlank() && !isNoise(it.text) }.let { dropRepeats(it) }
            val detected = WhisperLib.detectedLanguage(ctx).ifBlank { req.language }
            WhisperLib.freeContext(ctx)
            ctx = 0L
            pcm.delete()

            if (segments.isEmpty()) throw IOException("No speech was found in this audio.")

            var transcript = Transcript(
                id = UUID.randomUUID().toString(),
                title = req.title,
                createdAt = System.currentTimeMillis(),
                durationMs = durationMs,
                language = if (req.language != "auto" && req.language.isNotBlank()) req.language else detected,
                translated = translate,
                modelId = model.id,
                segments = segments,
            )
            TranscriptStore.save(transcript)

            // 4. notes
            savedId = transcript.id
            if (req.makeNotes && !cancelRequested) {
                _state.update { it.copy(phase = Phase.NOTES, progress = 0f, status = "Making key notes…") }
                try {
                    val isEnglish = translate || transcript.language == "en"
                    val notes = NotesMaker.make(context, segments, isEnglish, isCancelled = { cancelRequested }) { s ->
                        _state.update { it.copy(status = s) }
                    }
                    if (!cancelRequested) {
                        transcript = transcript.copy(notes = notes.sections, notesEngine = notes.engine)
                        TranscriptStore.save(transcript)
                    }
                } catch (e: Throwable) {
                    // notes are optional; the transcript is already saved
                }
            }

            _state.update { it.copy(phase = Phase.DONE, progress = 1f, status = "Done", resultId = transcript.id) }
        } catch (e: CancellationException) {
            _state.update { it.copy(phase = Phase.CANCELLED, status = "Cancelled") }
        } catch (e: Throwable) {
            if (savedId != null) {
                // transcript is safe; only the notes step failed
                _state.update { it.copy(phase = Phase.DONE, progress = 1f, status = "Done", resultId = savedId) }
            } else {
                _state.update { it.copy(phase = Phase.FAILED, status = "Failed", error = e.message ?: e.toString()) }
            }
        } finally {
            if (ctx != 0L) WhisperLib.freeContext(ctx)
            pcm.delete()
        }
    }

    private fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

    /** Removes the "same sentence again and again" loops whisper can fall into. */
    private fun dropRepeats(segments: List<Segment>): List<Segment> {
        val out = mutableListOf<Segment>()
        val recent = ArrayDeque<String>()
        for (s in segments) {
            // also collapse repeats inside one segment ("abc. abc. abc.")
            val parts = s.text.split(Regex("(?<=[.!?।])\\s+"))
            val kept = mutableListOf<String>()
            for (p in parts) {
                val n = norm(p)
                if (n.isEmpty()) continue
                if (kept.any { norm(it) == n }) continue
                kept += p.trim()
            }
            val text = kept.joinToString(" ")
            val key = norm(text)
            if (key.isEmpty() || key in recent) continue
            out += s.copy(text = text)
            recent.addLast(key)
            if (recent.size > 6) recent.removeFirst()
        }
        return out
    }

    /** whisper sometimes outputs things like "[Music]" or "(applause)" for non-speech. */
    private fun isNoise(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith("[") && t.endsWith("]")) || (t.startsWith("(") && t.endsWith(")")) || t == "♪" || t == "..."
    }
}
