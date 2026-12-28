package com.dogukan.isler

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings by lazy { Settings(this) }
    private val database by lazy { EncryptedDatabase.open(this, settings) }
    val dao by lazy { database.tasks() }
    val lock by lazy { AppLock { database.pins() } }
    val files by lazy { AttachmentFiles(this) }
    val reminders by lazy { Reminders(this, dao) }
    val repository by lazy { TaskRepository(this, dao, files, reminders) }
    val sync by lazy { SyncEngine(this, dao, files, settings, reminders) }

    val updater by lazy { Updater(this, settings) }

    override fun onCreate() {
        super.onCreate()
        reminders.createChannels()
        registerActivityLifecycleCallbacks(lock)
        SyncWorker.schedulePeriodic(this)
        SyncWorker.enqueue(this)
        scope.launch {
            reminders.refresh()
            files.removeOrphans(dao.attachmentIds().toSet())
        }
    }
}

val Context.app: App get() = applicationContext as App
