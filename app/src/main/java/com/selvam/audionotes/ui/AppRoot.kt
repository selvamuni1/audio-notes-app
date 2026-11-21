@file:OptIn(ExperimentalMaterial3Api::class)

package com.selvam.audionotes.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.selvam.audionotes.App
import com.selvam.audionotes.MainViewModel
import com.selvam.audionotes.Screen
import com.selvam.audionotes.data.MODELS
import com.selvam.audionotes.data.ModelManager
import com.selvam.audionotes.data.Settings
import com.selvam.audionotes.data.Transcript
import com.selvam.audionotes.data.TranscriptStore
import com.selvam.audionotes.data.WhisperModel
import com.selvam.audionotes.data.formatClock
import com.selvam.audionotes.data.modelById
import com.selvam.audionotes.export.ExportFormat
import com.selvam.audionotes.export.Exporters
import com.selvam.audionotes.job.JobManager
import com.selvam.audionotes.job.JobState
import com.selvam.audionotes.job.Phase
import com.selvam.audionotes.whisper.WhisperLib
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AppRoot(vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }

    // Open the result automatically when a job finishes while the app is open.
    val job by JobManager.state.collectAsStateWithLifecycle()
    LaunchedEffect(job.phase, job.resultId) {
        if (job.phase == Phase.DONE && job.resultId != null) {
            vm.screen = Screen.Result(job.resultId!!)
            JobManager.clearFinished()
        }
    }

    when (val s = vm.screen) {
        Screen.Home -> HomeScreen(vm, snackbar)
        Screen.SettingsScreen -> {
            BackHandler { vm.screen = Screen.Home }
            SettingsScreen(onBack = { vm.screen = Screen.Home })
        }
        is Screen.Result -> {
            BackHandler { vm.screen = Screen.Home }
            ResultScreen(vm, s.id, snackbar)
        }
    }
}

// ============================== HOME ==============================

@Composable
private fun HomeScreen(vm: MainViewModel, snackbar: SnackbarHostState) {
    val job by JobManager.state.collectAsStateWithLifecycle()
    val history by TranscriptStore.items.collectAsStateWithLifecycle()
    val settings by Settings.state.collectAsStateWithLifecycle()
    val installed by ModelManager.installed.collectAsStateWithLifecycle()
    val model = modelById(settings.modelId)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onFileReceived(uri, fromShare = false)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audio Notes") },
                actions = {
                    IconButton(onClick = { vm.screen = Screen.SettingsScreen }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (model.id !in installed) {
                item { ModelNeededCard(model) }
            }
            if (job.phase != Phase.IDLE) {
                item { JobCard(job) }
            }
            vm.pending?.let { p ->
                item { PendingCard(vm, p.name, model, model.id in installed, job.running) }
            }
            if (!job.running && vm.pending == null) {
                item {
                    Button(
                        onClick = { picker.launch(arrayOf("audio/*", "video/*")) },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Choose audio or video file")
                    }
                }
                item {
                    Text(
                        "Tip: in YTDLnis, tap Share on a finished download and pick \"Audio Notes\". " +
                            "Everything runs on your phone — no internet needed after the model is downloaded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (history.isNotEmpty()) {
                item {
                    Text("History", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                }
                items(history, key = { it.id }) { t ->
                    HistoryRow(t) { vm.screen = Screen.Result(t.id) }
                }
            }
        }
    }
}

@Composable
private fun ModelNeededCard(model: WhisperModel) {
    val progress by ModelManager.progress.collectAsStateWithLifecycle()
    val errors by ModelManager.errors.collectAsStateWithLifecycle()
    val p = progress[model.id]
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("One-time setup", style = MaterialTheme.typography.titleMedium)
            Text("Download the ${model.title} speech model (${model.sizeMb} MB). Needs internet once; after that the app works offline.")
            if (p != null) {
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                Text("${(p * 100).toInt()}%  ·  ${(p * model.sizeMb).toInt()} / ${model.sizeMb} MB", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { ModelManager.cancel(model) }) { Text("Cancel") }
            } else {
                errors[model.id]?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
                Button(onClick = { ModelManager.download(App.appScope, model) }) { Text("Download model") }
            }
        }
    }
}

@Composable
private fun JobCard(job: JobState) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(job.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            when (job.phase) {
                Phase.FAILED -> {
                    Text(job.error ?: "Something went wrong", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { JobManager.clearFinished() }) { Text("Dismiss") }
                }
                Phase.CANCELLED -> {
                    Text("Cancelled")
                    TextButton(onClick = { JobManager.clearFinished() }) { Text("Dismiss") }
                }
                Phase.DONE -> Text("Done")
                else -> {
                    Text(job.status, style = MaterialTheme.typography.bodyMedium)
                    if (job.progress > 0f) {
                        LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (job.liveText.isNotBlank()) {
                        Text(
                            job.liveText.takeLast(600),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(onClick = { JobManager.cancel() }) {
                        Text(if (job.phase == Phase.NOTES) "Skip notes" else "Cancel")
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingCard(vm: MainViewModel, name: String, model: WhisperModel, modelReady: Boolean, busy: Boolean) {
    var showLang by remember { mutableStateOf(false) }
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)

            Text("Output text", style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = vm.optEnglish, onClick = { vm.optEnglish = true },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("English") }
                SegmentedButton(
                    selected = !vm.optEnglish, onClick = { vm.optEnglish = false },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Same as audio") }
            }
            if (vm.optEnglish && !model.canTranslate) {
                Text(
                    "${model.title} can't translate. Pick another model in Settings for English output.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Spoken language: ", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { showLang = true }) { Text(WhisperLib.languageDisplayName(vm.optLanguage)) }
            }
            Text("Model: ${model.title}", style = MaterialTheme.typography.bodySmall)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.start() }, enabled = modelReady && !busy) { Text("Start") }
                OutlinedButton(onClick = { vm.pending = null }) { Text("Cancel") }
            }
        }
    }
    if (showLang) {
        LanguagePickerDialog(
            current = vm.optLanguage,
            onPick = { vm.optLanguage = it; showLang = false },
            onDismiss = { showLang = false },
        )
    }
}

@Composable
private fun HistoryRow(t: Transcript, onClick: () -> Unit) {
    val date = remember(t.createdAt) { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(t.createdAt)) }
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(14.dp)) {
            Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            val lang = WhisperLib.languageDisplayName(t.language)
            Text(
                "$date  ·  ${formatClock(t.durationMs)}  ·  " + (if (t.translated) "$lang → English" else lang) +
                    if (t.notes.isNotEmpty()) "  ·  notes" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ============================== RESULT ==============================

private class CreateDoc : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

@Composable
private fun ResultScreen(vm: MainViewModel, id: String, snackbar: SnackbarHostState) {
    val items by TranscriptStore.items.collectAsStateWithLifecycle()
    val t = items.firstOrNull { it.id == id }
    if (t == null) {
        LaunchedEffect(Unit) { vm.screen = Screen.Home }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var tab by remember { mutableIntStateOf(if (t.notes.isNotEmpty()) 0 else 1) }
    var menu by remember { mutableStateOf(false) }
    var shareDialog by remember { mutableStateOf(false) }
    var saveDialog by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pendingFormat by remember { mutableStateOf<ExportFormat?>(null) }
    var showTimes by remember { mutableStateOf(false) }

    val saver = rememberLauncherForActivityResult(CreateDoc()) { uri ->
        val f = pendingFormat
        if (uri != null && f != null) vm.saveTo(t, f, uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { vm.screen = Screen.Home }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { shareDialog = true }) { Icon(Icons.Filled.Share, contentDescription = "Share") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Save to phone…") }, onClick = { menu = false; saveDialog = true })
                            DropdownMenuItem(text = { Text("Copy everything") }, onClick = {
                                menu = false
                                clipboard.setText(AnnotatedString(Exporters.plainText(t)))
                                vm.message = "Copied"
                            })
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                                onClick = { menu = false; confirmDelete = true },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            val lang = WhisperLib.languageDisplayName(t.language)
            Text(
                "${formatClock(t.durationMs)}  ·  " + (if (t.translated) "$lang → English" else lang) + "  ·  ${modelById(t.modelId).title}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Key notes") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Full transcript") })
            }
            if (tab == 0) {
                NotesTab(vm, t) { clipboard.setText(AnnotatedString(Exporters.notesText(t))); vm.message = "Notes copied" }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Switch(checked = showTimes, onCheckedChange = { showTimes = it })
                        Spacer(Modifier.width(8.dp))
                        Text("Show times", modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(Exporters.paragraphs(t, showTimes).joinToString("\n\n")))
                            vm.message = "Transcript copied"
                        }) { Text("Copy") }
                    }
                    HorizontalDivider()
                    val paras = remember(t, showTimes) { Exporters.paragraphs(t, showTimes) }
                    SelectionContainer {
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(paras) { p -> Text(p, style = MaterialTheme.typography.bodyLarge) }
                        }
                    }
                }
            }
        }
    }

    if (shareDialog) {
        FormatDialog(
            title = "Share as",
            includeTextOption = true,
            onDismiss = { shareDialog = false },
            onPick = { f ->
                shareDialog = false
                scope.launch {
                    try {
                        context.startActivity(vm.shareIntent(t, f))
                    } catch (e: Exception) {
                        vm.message = "Share failed: ${e.message}"
                    }
                }
            },
        )
    }
    if (saveDialog) {
        FormatDialog(
            title = "Save as",
            includeTextOption = false,
            onDismiss = { saveDialog = false },
            onPick = { f ->
                saveDialog = false
                if (f != null) {
                    pendingFormat = f
                    saver.launch(Exporters.fileName(t, f) to f.mime)
                }
            },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this transcript?") },
            text = { Text("This can't be undone.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(t) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NotesTab(vm: MainViewModel, t: Transcript, onCopy: () -> Unit) {
    val busy = vm.notesBusyId == t.id
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (busy) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(vm.notesStatus)
                }
            }
        } else if (t.notes.isEmpty()) {
            item {
                Column {
                    Text("No notes yet.")
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { vm.redoNotes(t) }) { Text("Make key notes") }
                }
            }
        } else {
            items(t.notes) { sec ->
                Column {
                    Text(sec.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    sec.bullets.forEach { b ->
                        Row(Modifier.padding(bottom = 6.dp)) {
                            Text("•  ", style = MaterialTheme.typography.bodyLarge)
                            SelectionContainer { Text(b, style = MaterialTheme.typography.bodyLarge) }
                        }
                    }
                }
            }
            item {
                Text(
                    "Made with: ${t.notesEngine}" +
                        if (!t.translated && t.language != "en") "\nTip: choose \"English\" output for smarter Gemini Nano notes." else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onCopy) { Text("Copy notes") }
                    OutlinedButton(onClick = { vm.redoNotes(t) }) { Text("Redo notes") }
                }
            }
        }
    }
}

@Composable
private fun FormatDialog(title: String, includeTextOption: Boolean, onDismiss: () -> Unit, onPick: (ExportFormat?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (includeTextOption) {
                    Text(
                        "Plain text message",
                        modifier = Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp),
                    )
                }
                ExportFormat.entries.forEach { f ->
                    Text(f.label, modifier = Modifier.fillMaxWidth().clickable { onPick(f) }.padding(vertical = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun LanguagePickerDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val all = remember { listOf("auto" to "Auto detect") + WhisperLib.languages.sortedBy { it.second } }
    val shown = all.filter { query.isBlank() || it.second.contains(query, ignoreCase = true) || it.first.equals(query, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Spoken language (${WhisperLib.languages.size})") },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    singleLine = true, label = { Text("Search") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(shown, key = { it.first }) { (code, name) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(code) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = code == current, onClick = { onPick(code) })
                            Text(if (code == "auto") name else "$name ($code)")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

// ============================== SETTINGS ==============================

@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val s by Settings.state.collectAsStateWithLifecycle()
    val installed by ModelManager.installed.collectAsStateWithLifecycle()
    val progress by ModelManager.progress.collectAsStateWithLifecycle()
    val errors by ModelManager.errors.collectAsStateWithLifecycle()
    var showLang by remember { mutableStateOf(false) }
    var confirmDeleteModel by remember { mutableStateOf<WhisperModel?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text("Speech model", style = MaterialTheme.typography.titleMedium) }
            items(MODELS, key = { it.id }) { m ->
                val isInstalled = m.id in installed
                val p = progress[m.id]
                Card(Modifier.fillMaxWidth().clickable(enabled = isInstalled) { Settings.update { it.copy(modelId = m.id) } }) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = s.modelId == m.id,
                                onClick = { Settings.update { it.copy(modelId = m.id) } },
                            )
                            Column(Modifier.weight(1f)) {
                                Text("${m.title}  ·  ${m.sizeMb} MB", style = MaterialTheme.typography.titleSmall)
                                Text(m.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        when {
                            p != null -> {
                                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                                TextButton(onClick = { ModelManager.cancel(m) }) { Text("Cancel  ${(p * 100).toInt()}%") }
                            }
                            isInstalled -> TextButton(onClick = { confirmDeleteModel = m }) { Text("Downloaded · Delete") }
                            else -> {
                                errors[m.id]?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                                TextButton(onClick = { ModelManager.download(App.appScope, m) }) { Text("Download") }
                            }
                        }
                    }
                }
            }

            item { HorizontalDivider() }
            item { Column {
                Text("Speed vs. heat: ${s.threads} CPU threads", style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = s.threads.toFloat(),
                    onValueChange = { v -> Settings.update { it.copy(threads = v.toInt()) } },
                    valueRange = 2f..8f, steps = 5,
                )
                Text(
                    "Fewer threads keep the phone cooler; more threads finish faster. 4 is a good balance.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } }

            item { HorizontalDivider() }
            item { Column {
                Text("Default output", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = s.toEnglish, onClick = { Settings.update { it.copy(toEnglish = true) } },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text("English") }
                    SegmentedButton(
                        selected = !s.toEnglish, onClick = { Settings.update { it.copy(toEnglish = false) } },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text("Same as audio") }
                }
            } }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Default spoken language: ", modifier = Modifier.weight(1f))
                    TextButton(onClick = { showLang = true }) { Text(WhisperLib.languageDisplayName(s.language)) }
                }
            }
            item {
                SwitchRow("Start right away when a file is shared", s.autoStartOnShare) { v -> Settings.update { it.copy(autoStartOnShare = v) } }
            }
            item {
                SwitchRow("Make key notes automatically", s.autoNotes) { v -> Settings.update { it.copy(autoNotes = v) } }
            }
            item { HorizontalDivider() }
            item { GeminiStatusRow() }
            item { HorizontalDivider() }
            item {
                val info = remember { try { WhisperLib.systemInfo() } catch (_: Throwable) { "" } }
                Text(
                    "Speech recognition: whisper.cpp (OpenAI Whisper), ${WhisperLib.languages.size} languages, runs fully on this phone.\n" +
                        "Notes: Gemini Nano on-device when available, otherwise a basic offline method.\n\n$info",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showLang) {
        LanguagePickerDialog(
            current = s.language,
            onPick = { code -> Settings.update { it.copy(language = code) }; showLang = false },
            onDismiss = { showLang = false },
        )
    }
    confirmDeleteModel?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDeleteModel = null },
            title = { Text("Delete ${m.title} model?") },
            text = { Text("Frees ${m.sizeMb} MB. You can download it again later (needs internet).") },
            confirmButton = { TextButton(onClick = { ModelManager.delete(m); confirmDeleteModel = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDeleteModel = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun GeminiStatusRow() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("Checking…") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.selvam.audionotes.notes.NotesMaker.geminiStatus(context)
        }
    }
    Column {
        Text("Gemini Nano (smart notes)", style = MaterialTheme.typography.titleMedium)
        Text(status, style = MaterialTheme.typography.bodyMedium)
        Text(
            "Used for English notes. The one-time download happens in the background (Wi-Fi recommended). " +
                "Until it is ready, basic offline notes are used.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (status.startsWith("Not downloaded")) {
                TextButton(onClick = {
                    com.selvam.audionotes.notes.NotesMaker.startGeminiDownload(context)
                    refresh++
                }) { Text("Download now") }
            }
            TextButton(onClick = { refresh++ }) { Text("Refresh") }
        }
    }
}
