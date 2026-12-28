package com.dogukan.isler

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import java.io.IOException

/** Downloads the new version and hands it to Android's installer; data stays because the app is updated in place. */
@Composable
fun UpdateButton(version: AppVersion) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var label by remember(version) { mutableStateOf("${version.versionName} sürümüne güncelle") }
    var busy by remember { mutableStateOf(false) }
    Button({
        scope.launch {
            busy = true
            label = "İndiriliyor…"
            label = try {
                context.app.updater.download(version)
                context.startActivity(context.app.updater.installIntent())
                "Kurulumu başlat"
            } catch (e: IOException) {
                "İndirilemedi, tekrar dene"
            }
            busy = false
        }
    }, enabled = !busy) { Text(label) }
}
