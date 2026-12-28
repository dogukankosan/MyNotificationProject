package com.dogukan.isler

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class TaskDto(
    val id: String, val title: String, val note: String? = null, val status: Int, val isImportant: Boolean, val remindAt: Long? = null,
    val createdAt: Long, val updatedAt: Long, val completedAt: Long? = null, val isDeleted: Boolean,
)

@Serializable
data class AttachmentDto(
    val id: String, val taskId: String, val fileName: String, val contentType: String, val sizeBytes: Long, val createdAt: Long, val isDeleted: Boolean,
)

@Serializable
data class SyncRequest(val cursor: Long, val tasks: List<TaskDto>, val deletedAttachments: List<String>)

@Serializable
data class SyncResponse(val cursor: Long, val hasMore: Boolean, val tasks: List<TaskDto>, val attachments: List<AttachmentDto>)

class ApiException(val code: Int) : IOException(
    when (code) {
        400 -> "Kayıt reddedildi, telefonun saatini kontrol et"
        401 -> "API anahtarı geçersiz"
        503 -> "Sunucu ayarları eksik, tarayıcıda /health sayfasına bak"
        403, 405 -> "Hosting bu isteği engelliyor ($code)"
        413 -> "Ek dosya sunucu sınırından büyük"
        429 -> "Çok fazla istek, biraz bekle"
        else -> "Sunucu hatası ($code)"
    }
)

class UnexpectedResponse : IOException("Bu adres uygulamanın sunucusu gibi yanıt vermiyor")

class ApiClient(baseUrl: String, private val key: String) {
    private val base = baseUrl.toHttpUrl()

    /** Exactly 204: a wrong address or a Wi-Fi login page also answers "OK" to anything. */
    fun ping() = send(request("api/ping")) { if (it.code != 204) throw UnexpectedResponse() }

    fun sync(body: SyncRequest): SyncResponse =
        send(request("api/sync").post(json.encodeToString(body).toRequestBody("application/json".toMediaType()))) {
            json.decodeFromString(it.body.string())
        }

    fun upload(a: Attachment, file: File) {
        val body = file.asRequestBody(a.contentType.toMediaTypeOrNull())
        send(request("api/attachments/${a.id}") {
            addQueryParameter("taskId", a.taskId)
            addQueryParameter("fileName", a.fileName)
            addQueryParameter("createdAt", a.createdAt.toString())
        }.put(body)) { }
    }

    fun latestApp(): AppVersion? = send(request("api/app/latest")) { if (it.code == 204) null else json.decodeFromString<AppVersion>(it.body.string()) }

    fun downloadApp(target: File) = save("api/app/apk", target)
    fun download(id: String, target: File) = save("api/attachments/$id", target)

    private fun save(path: String, target: File) = send(request(path)) { response ->
        val temp = File(target.path + ".tmp")
        try {
            temp.outputStream().use { response.body.byteStream().copyTo(it) }
            if (!temp.renameTo(target)) throw IOException("Dosya kaydedilemedi")
        } finally {
            temp.delete()
        }
    }

    private fun request(path: String, query: HttpUrl.Builder.() -> Unit = {}) = Request.Builder()
        .url(base.newBuilder().addPathSegments(path).apply(query).build())
        .header("Authorization", "Bearer $key")

    private fun <T> send(request: Request.Builder, read: (Response) -> T): T = http.newCall(request.build()).execute().use {
        if (!it.isSuccessful) throw ApiException(it.code)
        try {
            read(it)
        } catch (e: SerializationException) {
            throw UnexpectedResponse()
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val http = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }
}

class SyncEngine(
    private val context: Context, private val dao: TaskDao, private val files: AttachmentFiles,
    private val settings: Settings, private val reminders: Reminders,
) {
    private val mutex = Mutex()

    /** Throws IOException when the server cannot be reached or refuses; safe to call again at any time. */
    suspend fun run() = mutex.withLock {
        if (!settings.isConfigured) return@withLock
        try {
            withContext(Dispatchers.IO) { exchange(ApiClient(settings.serverUrl, settings.apiKey)) }
            settings.setStatus("Son senkron: ${formatWhen(System.currentTimeMillis())}")
        } catch (e: IOException) {
            settings.setStatus("Senkron olmadı: ${if (e is ApiException || e is UnexpectedResponse) e.message else "sunucuya ulaşılamadı"}")
            throw e
        } finally {
            reminders.refresh()
            TaskWidget.refresh(context)
        }
    }

    private suspend fun exchange(api: ApiClient) {
        do {
            val tasks = dao.dirty()
            val removed = dao.deletedAttachments()
            val response = api.sync(SyncRequest(settings.cursor, tasks.map { it.toDto() }, removed))
            tasks.forEach { dao.markClean(it.id, it.updatedAt) }
            if (removed.isNotEmpty()) dao.removeAttachments(removed)
            dao.applyFromServer(response.tasks.map { it.toEntity() }, System.currentTimeMillis())
            response.attachments.forEach { applyAttachment(it) }
            dao.purgeDeleted()
            settings.cursor = response.cursor
        } while (response.hasMore || tasks.isNotEmpty())

        // One file the server refuses must not hold back the ones after it.
        var refused: ApiException? = null
        for (attachment in dao.toUpload()) {
            val file = files.file(attachment.id)
            if (file.exists()) try {
                api.upload(attachment, file)
                dao.markUploaded(attachment.id)
            } catch (e: ApiException) {
                if (e.code >= 500 || e.code == 401 || e.code == 429) throw e
                refused = e
            }
        }
        refused?.let { throw it }
    }

    private suspend fun applyAttachment(dto: AttachmentDto) {
        val local = dao.findAttachment(dto.id)
        when {
            dto.isDeleted -> {
                dao.removeAttachments(listOf(dto.id))
                files.file(dto.id).delete()
            }
            local == null -> dao.upsertAttachment(
                Attachment(dto.id, dto.taskId, dto.fileName, dto.contentType, dto.sizeBytes, dto.createdAt, uploaded = true)
            )
            else -> dao.markUploaded(dto.id)
        }
    }

    /** Downloads the file if this phone does not have it (for example after a reinstall). */
    suspend fun ensureLocal(attachment: Attachment) = withContext(Dispatchers.IO) {
        val file = files.file(attachment.id)
        if (!file.exists()) ApiClient(settings.serverUrl, settings.apiKey).download(attachment.id, file)
    }

    suspend fun test(url: String, key: String) = withContext(Dispatchers.IO) { ApiClient(url, key).ping() }

    /** A different server knows nothing of this phone's data, so everything is offered again. */
    suspend fun connect(url: String, key: String) = mutex.withLock {
        val moved = url != settings.serverUrl
        settings.saveServer(url, key)
        if (moved) resetProgress()
    }

    suspend fun resendAll() = mutex.withLock { resetProgress() }

    private suspend fun resetProgress() {
        settings.cursor = 0
        dao.markAllDirty()
        dao.markAllNotUploaded()
    }

    private fun Task.toDto() = TaskDto(id, title, note, if (done) 1 else 0, important, remindAt, createdAt, updatedAt, completedAt, deleted)
    private fun TaskDto.toEntity() = Task(id, title, note, status == 1, isImportant, remindAt, createdAt, updatedAt, completedAt, isDeleted, dirty = false)
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        applicationContext.app.sync.run()
        Result.success()
    } catch (e: ApiException) {
        // A wrong key or rejected request will not fix itself; the next edit or app start tries again.
        if (e.code >= 500 || e.code == 429 || e.code == 409) Result.retry() else Result.failure()
    } catch (e: IOException) {
        Result.retry()
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** REPLACE is safe: a cancelled run leaves its rows dirty, and re-sending them is a no-op on the server. */
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "sync", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build(),
            )
        }

        fun schedulePeriodic(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "sync-periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(3, TimeUnit.HOURS).setConstraints(online).build(),
            )
        }
    }
}
