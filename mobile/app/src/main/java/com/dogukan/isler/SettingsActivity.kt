package com.dogukan.isler

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.io.IOException
import android.provider.Settings as SystemSettings

class SettingsActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { Protected { Screen() } } }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() = Scaffold(
        topBar = { TopAppBar({ Text("Ayarlar") }, navigationIcon = { AppIconButton(R.drawable.ic_back, "Geri") { finish() } }) },
    ) { insets ->
        Column(Modifier.padding(insets).imePadding().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Server()
            HorizontalDivider()
            Appearance()
            HorizontalDivider()
            PinSettings()
            HorizontalDivider()
            Permissions()
            val widgets = getSystemService(AppWidgetManager::class.java)
            if (widgets.isRequestPinAppWidgetSupported) {
                HorizontalDivider()
                Button({ widgets.requestPinAppWidget(ComponentName(this@SettingsActivity, TaskWidget::class.java), null, null) }) {
                    Text("Ana ekrana widget ekle")
                }
            }
            HorizontalDivider()
            Update()
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Appearance() {
        Text("Tema", style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ThemeChoice.entries.forEachIndexed { index, choice ->
                SegmentedButton(app.settings.theme == choice, {
                    app.settings.theme = choice
                    recreate()
                }, SegmentedButtonDefaults.itemShape(index, ThemeChoice.entries.size)) { Text(choice.label, maxLines = 1) }
            }
        }
    }

    @Composable
    private fun PinSettings() {
        val scope = rememberCoroutineScope()
        var current by remember { mutableStateOf("") }
        var new by remember { mutableStateOf("") }
        var repeat by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { if (app.lock.isDefault()) message = "Şifre hâlâ 1234. Kendine özel bir şifre belirle." }

        Text("Uygulama şifresi", style = MaterialTheme.typography.titleMedium)
        PinField("Şimdiki şifre", current) { current = it }
        PinField("Yeni şifre (4 rakam)", new) { new = it }
        PinField("Yeni şifre tekrar", repeat) { repeat = it }
        Button({
            when {
                !PinRules.isValid(new) -> message = "Yeni şifre 4 rakam olmalı"
                new != repeat -> message = "Yeni şifreler aynı değil"
                else -> scope.launch {
                    busy = true
                    message = if (app.lock.change(current, new)) {
                        new = ""
                        repeat = ""
                        "Şifre değiştirildi"
                    } else app.lock.failureText()
                    current = ""
                    busy = false
                }
            }
        }, enabled = !busy) { Text("Şifreyi değiştir") }
        if (message.isNotEmpty()) Text(message)
    }

    @Composable
    private fun PinField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
        value, { onChange(it.filter { c -> c in '0'..'9' }.take(PinRules.LENGTH)) }, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )

    @Composable
    private fun Update() {
        val scope = rememberCoroutineScope()
        val available by app.updater.available.collectAsStateWithLifecycle()
        var message by remember { mutableStateOf("") }
        Text("Sürüm ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
        val version = available
        if (version != null) UpdateButton(version) else Button({
            scope.launch {
                message = "Kontrol ediliyor…"
                message = try {
                    app.updater.check()
                    if (!app.settings.isConfigured) "Önce sunucuyu ayarla" else if (app.updater.available.value == null) "Uygulama güncel" else ""
                } catch (e: IOException) {
                    "Kontrol edilemedi: ${if (e is ApiException) e.message else "sunucuya ulaşılamadı"}"
                }
            }
        }) { Text("Güncelleme kontrol et") }
        if (message.isNotEmpty()) Text(message)
    }

    @Composable
    private fun Server() {
        val scope = rememberCoroutineScope()
        var url by rememberSaveable { mutableStateOf(app.settings.serverUrl) }
        var key by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val status by app.settings.status.collectAsStateWithLifecycle()

        Text("Sunucu", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            url, { url = it }, Modifier.fillMaxWidth(), label = { Text("API adresi") }, placeholder = { Text("https://isler.ornek.com") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("API anahtarı") },
            placeholder = { Text(if (app.settings.isConfigured) "Kayıtlı (değiştirmek için yaz)" else "Anahtarı yapıştır") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Button({
            val address = ServerUrl.normalize(url)
            val usedKey = key.ifEmpty { app.settings.apiKey }
            when {
                address == null -> message = "Adres geçersiz. İnternet adresleri https ile başlamalı; http sadece yerel ağ IP'sinde olur."
                usedKey.isEmpty() -> message = "API anahtarını gir"
                usedKey.any { it !in '!'..'~' } -> message = "Anahtarda geçersiz karakter var, yeniden kopyala"
                else -> scope.launch {
                    busy = true
                    message = "Bağlanıyor…"
                    try {
                        app.sync.test(address, usedKey)
                        app.sync.connect(address, usedKey)
                        url = address
                        key = ""
                        message = "Bağlandı ve kaydedildi"
                        SyncWorker.enqueue(this@SettingsActivity)
                    } catch (e: ApiException) {
                        message = "Kaydedilmedi: ${e.message}"
                    } catch (e: IOException) {
                        message = if (e is UnexpectedResponse) "Kaydedilmedi: ${e.message}" else "Kaydedilmedi, sunucuya ulaşılamadı. Adresi ve interneti kontrol et."
                    } finally {
                        busy = false
                    }
                }
            }
        }, enabled = !busy) { Text("Bağlan ve kaydet") }
        if (message.isNotEmpty()) Text(message)
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        if (app.settings.isConfigured) TextButton({
            scope.launch {
                app.sync.resendAll()
                SyncWorker.enqueue(this@SettingsActivity)
                message = "Tüm kayıtlar yeniden gönderiliyor"
            }
        }) { Text("Tüm kayıtları yeniden gönder") }
    }

    @SuppressLint("BatteryLife") // sideloaded reminder app; the user asks for this explicitly
    @Composable
    private fun Permissions() {
        var refresh by remember { mutableIntStateOf(0) }
        LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }
        val notifications = getSystemService(NotificationManager::class.java)
        val own = Uri.parse("package:$packageName")
        val state = remember(refresh) {
            Triple(
                notifications.areNotificationsEnabled(),
                Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent(),
                getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
            )
        }

        Text("Bildirimlerin gecikmemesi için", style = MaterialTheme.typography.titleMedium)
        Item("Bildirim izni", state.first) {
            startActivity(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName))
        }
        if (Build.VERSION.SDK_INT >= 34) Item("Tam ekran alarm", state.second) {
            startActivity(Intent(SystemSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, own))
        }
        Item("Pil kısıtlaması kapalı", state.third) { startActivity(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, own)) }
        if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
            // HyperOS has no API to read these two, so they cannot show a state.
            Item("Otomatik başlatma (Xiaomi)", null) {
                openOrAppInfo(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
            }
            Item("Kilit ekranında göster (Xiaomi)", null) {
                openOrAppInfo(Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", packageName))
            }
        }
        Item("Bildirim sesi", null) {
            startActivity(
                Intent(SystemSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName).putExtra(SystemSettings.EXTRA_CHANNEL_ID, Reminders.REMINDER)
            )
        }
        val scope = rememberCoroutineScope()
        var tested by remember { mutableStateOf(false) }
        Button({
            tested = true
            scope.launch { app.repository.create("Test alarmı", null, System.currentTimeMillis() + 15_000, true, emptyList()) }
        }) { Text("15 saniye sonra test alarmı çal") }
        if (tested) Text("Ekranı kilitle ve bekle.")
    }

    private fun openOrAppInfo(intent: Intent) = try {
        startActivity(intent)
    } catch (e: Exception) { // missing or not exported, depending on the HyperOS version
        startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    @Composable
    private fun Item(label: String, granted: Boolean?, onClick: () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        if (granted == true) AppIcon(R.drawable.ic_check, "Tamam", MaterialTheme.colorScheme.primary)
        TextButton(onClick) { Text(if (granted == false) "İzin ver" else "Aç") }
    }
}
