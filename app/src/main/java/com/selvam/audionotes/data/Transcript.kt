package com.selvam.audionotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Segment(val startMs: Long, val endMs: Long, val text: String)

data class NoteSection(val title: String, val bullets: List<String>)

data class Transcript(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationMs: Long,
    val language: String,
    val translated: Boolean,
    val modelId: String,
    val segments: List<Segment>,
    val notes: List<NoteSection> = emptyList(),
    val notesEngine: String = "",
) {
    val fullText: String
        get() = segments.joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("createdAt", createdAt)
        put("durationMs", durationMs)
        put("language", language)
        put("translated", translated)
        put("modelId", modelId)
        put("notesEngine", notesEngine)
        put("segments", JSONArray().apply {
            segments.forEach { s ->
                put(JSONObject().put("start", s.startMs).put("end", s.endMs).put("text", s.text))
            }
        })
        put("notes", JSONArray().apply {
            notes.forEach { n ->
                put(JSONObject().put("title", n.title).put("bullets", JSONArray(n.bullets)))
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): Transcript {
            val segs = o.optJSONArray("segments") ?: JSONArray()
            val notes = o.optJSONArray("notes") ?: JSONArray()
            return Transcript(
                id = o.getString("id"),
                title = o.optString("title"),
                createdAt = o.optLong("createdAt"),
                durationMs = o.optLong("durationMs"),
                language = o.optString("language"),
                translated = o.optBoolean("translated"),
                modelId = o.optString("modelId"),
                notesEngine = o.optString("notesEngine"),
                segments = (0 until segs.length()).map { i ->
                    val s = segs.getJSONObject(i)
                    Segment(s.optLong("start"), s.optLong("end"), s.optString("text"))
                },
                notes = (0 until notes.length()).map { i ->
                    val n = notes.getJSONObject(i)
                    val b = n.optJSONArray("bullets") ?: JSONArray()
                    NoteSection(n.optString("title"), (0 until b.length()).map { b.getString(it) })
                },
            )
        }
    }
}

object TranscriptStore {
    private lateinit var dir: File
    private val _items = MutableStateFlow<List<Transcript>>(emptyList())
    val items: StateFlow<List<Transcript>> = _items.asStateFlow()

    fun init(context: Context) {
        dir = File(context.filesDir, "transcripts").apply { mkdirs() }
        reload()
    }

    @Synchronized
    fun reload() {
        _items.value = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f ->
                try { Transcript.fromJson(JSONObject(f.readText())) } catch (_: Exception) { null }
            }
            .sortedByDescending { it.createdAt }
    }

    fun get(id: String): Transcript? = _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun save(t: Transcript) {
        val f = File(dir, "${t.id}.json")
        val tmp = File(dir, "${t.id}.json.tmp")
        tmp.writeText(t.toJson().toString())
        tmp.renameTo(f)
        _items.value = (_items.value.filter { it.id != t.id } + t).sortedByDescending { it.createdAt }
    }

    @Synchronized
    fun delete(id: String) {
        File(dir, "$id.json").delete()
        _items.value = _items.value.filter { it.id != id }
    }
}

fun formatClock(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s) else String.format(java.util.Locale.US, "%02d:%02d", m, s)
}
