package com.dogukan.isler

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

@Serializable
data class AppVersion(val versionCode: Int, val versionName: String, val sha256: String, val sizeBytes: Long, val notes: String? = null)

/** Offers the APK published on the user's own server. Android itself refuses one that is not signed with this app's key. */
class Updater(private val context: Context, private val settings: Settings) {
    private val _available = MutableStateFlow<AppVersion?>(null)
    val available: StateFlow<AppVersion?> get() = _available
    private val file = File(context.cacheDir, "update/isler.apk")

    suspend fun check() = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) return@withContext
        _available.value = client().latestApp()?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
        if (_available.value == null) file.delete()
    }

    suspend fun download(version: AppVersion) = withContext(Dispatchers.IO) {
        if (file.exists() && sha256(file) == version.sha256.lowercase()) return@withContext
        file.parentFile!!.mkdirs()
        client().downloadApp(file)
        if (sha256(file) != version.sha256.lowercase()) {
            file.delete()
            throw IOException("İndirilen dosya bozuk, tekrar dene")
        }
    }

    /** The screen that must be opened next: first the permission to install, then the installer. */
    fun installIntent(): Intent =
        if (!context.packageManager.canRequestPackageInstalls()) Intent(ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        else Intent(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.files", file), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun client() = ApiClient(settings.serverUrl, settings.apiKey)

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
