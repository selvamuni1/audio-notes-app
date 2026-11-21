package com.selvam.audionotes

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.selvam.audionotes.data.ModelManager
import com.selvam.audionotes.data.Settings
import com.selvam.audionotes.data.Transcript
import com.selvam.audionotes.data.TranscriptStore
import com.selvam.audionotes.data.modelById
import com.selvam.audionotes.export.ExportFormat
import com.selvam.audionotes.export.Exporters
import com.selvam.audionotes.job.JobManager
import com.selvam.audionotes.job.TranscriptionService
import com.selvam.audionotes.notes.NotesMaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface Screen {
    data object Home : Screen
    data object SettingsScreen : Screen
    data class Result(val id: String) : Screen
}

data class PendingFile(val uri: Uri, val name: String)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    var screen by mutableStateOf<Screen>(Screen.Home)
    var pending by mutableStateOf<PendingFile?>(null)
    var optEnglish by mutableStateOf(Settings.current.toEnglish)
    var optLanguage by mutableStateOf(Settings.current.language)
    var notesBusyId by mutableStateOf<String?>(null)
    var notesStatus by mutableStateOf("")
    var message by mutableStateOf<String?>(null)

    private val ctx get() = getApplication<Application>()

    fun onFileReceived(uri: Uri, fromShare: Boolean) {
        val name = displayName(uri)
        val s = Settings.current
        optEnglish = s.toEnglish
        optLanguage = s.language
        pending = PendingFile(uri, name)
        screen = Screen.Home
        val modelReady = ModelManager.isInstalled(modelById(s.modelId))
        if (fromShare && s.autoStartOnShare && modelReady && !JobManager.state.value.running) {
            start()
        }
    }

    fun start() {
        val p = pending ?: return
        if (JobManager.state.value.running) {
            message = "Another file is still being transcribed."
            return
        }
        val s = Settings.current
        val model = modelById(s.modelId)
        if (!ModelManager.isInstalled(model)) {
            message = "Download the ${model.title} speech model first."
            return
        }
        TranscriptionService.start(ctx, p.uri, p.name, optEnglish, optLanguage, model.id, s.threads, s.autoNotes)
        pending = null
    }

    fun redoNotes(t: Transcript) {
        if (notesBusyId != null) return
        notesBusyId = t.id
        notesStatus = "Making key notes…"
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    NotesMaker.make(ctx, t.segments, t.translated || t.language == "en") { s ->
                        viewModelScope.launch(Dispatchers.Main) { notesStatus = s }
                    }
                }
                TranscriptStore.save(t.copy(notes = r.sections, notesEngine = r.engine))
            } catch (e: Throwable) {
                message = "Could not make notes: ${e.message}"
            } finally {
                notesBusyId = null
            }
        }
    }

    fun delete(t: Transcript) {
        TranscriptStore.delete(t.id)
        screen = Screen.Home
    }

    fun saveTo(t: Transcript, format: ExportFormat, uri: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri)?.use { Exporters.write(t, format, it) }
                        ?: error("Could not open file")
                }
                message = "Saved ${Exporters.fileName(t, format)}"
            } catch (e: Throwable) {
                message = "Save failed: ${e.message}"
            }
        }
    }

    /** Builds a share intent for a file export (null format = plain text message). */
    suspend fun shareIntent(t: Transcript, format: ExportFormat?): Intent = withContext(Dispatchers.IO) {
        val send = if (format == null) {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, t.title)
                putExtra(Intent.EXTRA_TEXT, Exporters.plainText(t))
            }
        } else {
            val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val f = File(dir, Exporters.fileName(t, format))
            f.outputStream().use { Exporters.write(t, format, it) }
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            Intent(Intent.ACTION_SEND).apply {
                type = format.mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, t.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        Intent.createChooser(send, "Share").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun displayName(uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Audio"
    }
}
