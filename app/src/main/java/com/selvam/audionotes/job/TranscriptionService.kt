package com.selvam.audionotes.job

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.selvam.audionotes.App
import com.selvam.audionotes.MainActivity
import com.selvam.audionotes.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
/** Keeps transcription running when the screen is off or you switch apps. */
class TranscriptionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            JobManager.cancel()
            return START_NOT_STICKY
        }
        val uri = intent?.data
        if (uri == null || running) {
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        running = true
        val req = JobRequest(
            uri = uri,
            title = intent.getStringExtra(EXTRA_TITLE) ?: "Audio",
            toEnglish = intent.getBooleanExtra(EXTRA_ENGLISH, true),
            language = intent.getStringExtra(EXTRA_LANGUAGE) ?: "auto",
            modelId = intent.getStringExtra(EXTRA_MODEL) ?: "small",
            threads = intent.getIntExtra(EXTRA_THREADS, 4),
            makeNotes = intent.getBooleanExtra(EXTRA_NOTES, true),
        )

        ServiceCompat.startForeground(
            this, NOTIF_ID, progressNotification(req.title, "Starting…", 0, true),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioNotes:transcribe").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }

        val nm = getSystemService(NotificationManager::class.java)
        val updater = scope.launch {
            JobManager.state.sample(1000).collect { s -> // at most one update per second
                if (s.running) {
                    nm.notify(NOTIF_ID, progressNotification(s.title, s.status, (s.progress * 100).toInt(), s.progress <= 0f))
                }
            }
        }

        scope.launch(Dispatchers.IO) {
            JobManager.run(applicationContext, req)
            updater.cancel()
            val s = JobManager.state.value
            ServiceCompat.stopForeground(this@TranscriptionService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            nm.notify(DONE_NOTIF_ID, finishedNotification(s))
            wakeLock?.release()
            running = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun openAppIntent(transcriptId: String? = null): PendingIntent {
        val i = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (transcriptId != null) putExtra(MainActivity.EXTRA_OPEN_TRANSCRIPT, transcriptId)
        }
        return PendingIntent.getActivity(
            this, transcriptId?.hashCode() ?: 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun progressNotification(title: String, text: String, progress: Int, indeterminate: Boolean): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, TranscriptionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, App.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_notes)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(openAppIntent())
            .addAction(0, "Cancel", cancel)
            .build()
    }

    private fun finishedNotification(s: JobState): Notification {
        val (title, text) = when (s.phase) {
            Phase.DONE -> "Transcript ready" to s.title
            Phase.CANCELLED -> "Cancelled" to s.title
            else -> "Transcription failed" to (s.error ?: s.title)
        }
        return NotificationCompat.Builder(this, App.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_notes)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(s.resultId))
            .build()
    }

    companion object {
        private const val NOTIF_ID = 10
        private const val DONE_NOTIF_ID = 11
        private const val ACTION_CANCEL = "com.selvam.audionotes.CANCEL"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ENGLISH = "english"
        private const val EXTRA_LANGUAGE = "language"
        private const val EXTRA_MODEL = "model"
        private const val EXTRA_THREADS = "threads"
        private const val EXTRA_NOTES = "notes"

        fun start(context: Context, uri: Uri, title: String, toEnglish: Boolean, language: String, modelId: String, threads: Int, notes: Boolean) {
            val i = Intent(context, TranscriptionService::class.java).apply {
                setDataAndType(uri, context.contentResolver.getType(uri) ?: "audio/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ENGLISH, toEnglish)
                putExtra(EXTRA_LANGUAGE, language)
                putExtra(EXTRA_MODEL, modelId)
                putExtra(EXTRA_THREADS, threads)
                putExtra(EXTRA_NOTES, notes)
            }
            ContextCompat.startForegroundService(context, i)
        }

    }
}
