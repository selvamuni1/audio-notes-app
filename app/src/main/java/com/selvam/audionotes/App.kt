package com.selvam.audionotes

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.selvam.audionotes.data.ModelManager
import com.selvam.audionotes.data.Settings
import com.selvam.audionotes.data.TranscriptStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        ModelManager.init(this)
        TranscriptStore.init(this)

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Transcription progress", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Transcript ready", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    companion object {
        const val CHANNEL_PROGRESS = "progress"
        const val CHANNEL_DONE = "done"

        /** Lives as long as the app process (used for model downloads). */
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
