package com.selvam.audionotes.notes

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import com.selvam.audionotes.data.NoteSection
import com.selvam.audionotes.data.Segment
import com.selvam.audionotes.data.formatClock
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Makes "key notes" from a transcript, fully on-device.
 *  1. Gemini Nano (ML Kit GenAI Summarization) when the text is English and the phone supports it.
 *  2. Otherwise a simple key-sentence picker that works for every language.
 */
object NotesMaker {
    private const val TAG = "NotesMaker"
    const val ENGINE_GEMINI = "Gemini Nano (on-device)"
    const val ENGINE_BASIC = "Basic key sentences (on-device)"

    private const val MAX_WORDS_PER_PART = 1800

    data class Result(val sections: List<NoteSection>, val engine: String)

    /** Must be called from a background thread. */
    fun make(
        context: Context,
        segments: List<Segment>,
        isEnglish: Boolean,
        isCancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit,
    ): Result {
        val parts = splitIntoParts(segments)
        if (parts.isEmpty()) return Result(emptyList(), ENGINE_BASIC)

        if (isEnglish) {
            try {
                val gemini = tryGemini(context, parts, onStatus, isCancelled)
                if (gemini != null) return Result(gemini, ENGINE_GEMINI)
            } catch (e: Throwable) {
                Log.w(TAG, "Gemini Nano notes failed, using basic notes", e)
            }
        }
        onStatus("Picking key sentences…")
        return Result(basicNotes(parts), ENGINE_BASIC)
    }

    private data class Part(val startMs: Long, val endMs: Long, val text: String, val sentences: List<String>)

    private fun splitIntoParts(segments: List<Segment>): List<Part> {
        val parts = mutableListOf<Part>()
        var cur = mutableListOf<Segment>()
        var words = 0
        fun flush() {
            if (cur.isEmpty()) return
            val text = cur.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()
            if (text.isNotBlank()) {
                parts += Part(cur.first().startMs, cur.last().endMs, text, cur.map { it.text.trim() }.filter { it.isNotBlank() })
            }
            cur = mutableListOf()
            words = 0
        }
        for (s in segments) {
            val w = s.text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
            if (words + w > MAX_WORDS_PER_PART && cur.isNotEmpty()) flush()
            cur += s
            words += w
        }
        flush()
        return parts
    }

    private fun title(i: Int, total: Int, p: Part): String =
        if (total == 1) "Key notes" else "Part ${i + 1} · ${formatClock(p.startMs)} – ${formatClock(p.endMs)}"

    // ---------------- Gemini Nano ----------------

    @Volatile private var downloadStarted = false
    @Volatile var geminiDownloadInfo: String = ""
        private set

    private fun newSummarizer(context: Context): Summarizer = Summarization.getClient(
        SummarizerOptions.builder(context)
            .setInputType(SummarizerOptions.InputType.ARTICLE)
            .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
            .setLanguage(SummarizerOptions.Language.ENGLISH)
            .build()
    )

    /** Human-readable Gemini Nano status for Settings. Background thread only. */
    fun geminiStatus(context: Context): String {
        val sm = newSummarizer(context)
        return try {
            when (sm.checkFeatureStatus().get(15, TimeUnit.SECONDS)) {
                FeatureStatus.AVAILABLE -> "Ready (works offline)"
                FeatureStatus.DOWNLOADING -> "Downloading in the background… $geminiDownloadInfo".trim()
                FeatureStatus.DOWNLOADABLE -> "Not downloaded yet"
                else -> "Not available on this phone — basic notes will be used"
            }
        } catch (e: Throwable) {
            "Not available (${e.javaClass.simpleName}) — basic notes will be used"
        } finally {
            sm.close()
        }
    }

    /** Starts the one-time Gemini Nano download in the background. Never blocks. */
    fun startGeminiDownload(context: Context) {
        if (downloadStarted) return
        downloadStarted = true
        val sm = newSummarizer(context.applicationContext)
        try {
            sm.downloadFeature(object : DownloadCallback {
                private var total = 0L
                override fun onDownloadStarted(bytesToDownload: Long) {
                    total = bytesToDownload
                    geminiDownloadInfo = if (total > 0) "(${total / 1_000_000} MB)" else ""
                }
                override fun onDownloadFailed(e: GenAiException) {
                    Log.w(TAG, "Gemini Nano download failed", e)
                    geminiDownloadInfo = "failed: ${e.message}"
                    downloadStarted = false
                    sm.close()
                }
                override fun onDownloadProgress(totalBytesDownloaded: Long) {
                    geminiDownloadInfo = if (total > 0) "${totalBytesDownloaded * 100 / total}%" else "${totalBytesDownloaded / 1_000_000} MB"
                }
                override fun onDownloadCompleted() {
                    geminiDownloadInfo = "done"
                    sm.close()
                }
            })
        } catch (e: Throwable) {
            Log.w(TAG, "Could not start Gemini Nano download", e)
            downloadStarted = false
            sm.close()
        }
    }

    private fun tryGemini(context: Context, parts: List<Part>, onStatus: (String) -> Unit, isCancelled: () -> Boolean): List<NoteSection>? {
        val summarizer = newSummarizer(context)
        try {
            onStatus("Checking on-device AI…")
            when (summarizer.checkFeatureStatus().get(15, TimeUnit.SECONDS)) {
                FeatureStatus.AVAILABLE -> Unit
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    // Don't make the user wait: download in the background, use basic notes this time.
                    startGeminiDownload(context)
                    return null
                }
                else -> return null
            }

            val sections = mutableListOf<NoteSection>()
            parts.forEachIndexed { i, p ->
                if (isCancelled()) return if (sections.isEmpty()) null else sections
                onStatus("Making notes ${i + 1}/${parts.size} with Gemini Nano…")
                val bullets = if (p.text.length < 450) {
                    listOf(p.text)
                } else {
                    val summary = summarizer.runInference(SummarizationRequest.builder(p.text).build())
                        .get(120, TimeUnit.SECONDS).summary
                    toBullets(summary)
                }
                sections += NoteSection(title(i, parts.size, p), bullets)
            }

            // For long audio, add a short overview made from all the part notes.
            if (sections.size > 1 && !isCancelled()) {
                val joined = sections.flatMap { it.bullets }.joinToString(" ")
                if (joined.length >= 450) {
                    onStatus("Writing overview…")
                    val input = joined.split(" ").take(MAX_WORDS_PER_PART).joinToString(" ")
                    try {
                        val overview = summarizer.runInference(SummarizationRequest.builder(input).build())
                            .get(120, TimeUnit.SECONDS).summary
                        sections.add(0, NoteSection("Overview", toBullets(overview)))
                    } catch (e: Throwable) {
                        Log.w(TAG, "overview failed", e)
                    }
                }
            }
            return sections
        } finally {
            summarizer.close()
        }
    }

    private fun toBullets(summary: String): List<String> =
        summary.lines()
            .map { it.trim().trimStart('*', '-', '•', '·').trim() }
            .filter { it.isNotBlank() }

    // ---------------- Basic key sentences (any language) ----------------

    private val stopWords = setOf(
        "the", "and", "for", "that", "this", "with", "you", "are", "was", "but", "have", "not", "they",
        "his", "her", "she", "him", "our", "your", "from", "what", "all", "can", "will", "just", "there",
        "their", "about", "which", "when", "would", "like", "been", "were", "one", "into", "more", "then",
        "them", "some", "out", "has", "had", "its", "also", "very", "how", "who", "did", "get", "got",
        "know", "going", "yeah", "okay", "right", "really", "think", "thing", "things", "because", "so",
    )

    private fun basicNotes(parts: List<Part>): List<NoteSection> =
        parts.mapIndexed { i, p ->
            NoteSection(title(i, parts.size, p), keySentences(p, 5))
        }

    private fun splitSentences(p: Part): List<String> {
        val bySentence = p.text.split(Regex("(?<=[.!?।॥])\\s+")).map { it.trim() }.filter { it.length > 15 }
        // Many languages come back from whisper with little punctuation; use segments then.
        return if (bySentence.size >= 4) bySentence else p.sentences
    }

    private fun keySentences(p: Part, n: Int): List<String> {
        val seen = HashSet<String>()
        val sentences = splitSentences(p).filter { seen.add(it.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()) }
        if (sentences.size <= n) return sentences
        val tokenize = { s: String ->
            s.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.length >= 3 && it !in stopWords }
        }
        val freq = HashMap<String, Int>()
        sentences.forEach { s -> tokenize(s).forEach { w -> freq[w] = (freq[w] ?: 0) + 1 } }
        val scored = sentences.mapIndexed { idx, s ->
            val toks = tokenize(s)
            val score = if (toks.isEmpty()) 0.0 else toks.sumOf { (freq[it] ?: 0).toDouble() } / sqrt(toks.size.toDouble())
            Triple(idx, s, score)
        }
        return scored.sortedByDescending { it.third }.take(n).sortedBy { it.first }.map { it.second }
    }
}
