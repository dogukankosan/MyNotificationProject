package com.dogukan.isler

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

class MainActivity : BaseActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { AppTheme { Protected { Main() } } }
    }

    override fun onStart() {
        super.onStart()
        SyncWorker.enqueue(this)
        app.scope.launch { runCatching { app.updater.check() } } // offline is normal; the next start asks again
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Main() {
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var search by rememberSaveable { mutableStateOf("") }
        val allPending by remember { app.dao.pending() }.collectAsStateWithLifecycle(null)
        val allCompleted by remember { app.dao.completed() }.collectAsStateWithLifecycle(null)
        val pending = remember(allPending, search) { allPending?.search(search) }
        val completed = remember(allCompleted, search) { allCompleted?.search(search) }
        val withFiles by remember { app.dao.tasksWithAttachments() }.collectAsStateWithLifecycle(emptyList())
        val waiting by remember { app.dao.dirtyCount() }.collectAsStateWithLifecycle(0)
        val status by app.settings.status.collectAsStateWithLifecycle()
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
        val update by app.updater.available.collectAsStateWithLifecycle()
        var missing by remember { mutableIntStateOf(0) }
        LifecycleResumeEffect(Unit) { missing = missingPermissions(); now = System.currentTimeMillis(); onPauseOrDispose { } }

        fun toggle(task: Task) = scope.launch {
            app.repository.setDone(task.id, !task.done)
            if (!task.done && snackbar.showSnackbar("Tamamlandı", "Geri al") == SnackbarResult.ActionPerformed) app.repository.setDone(task.id, false)
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("İşler")
                            val line = when {
                                !app.settings.isConfigured -> "Sunucu ayarlanmadı, kayıtlar telefonda"
                                waiting > 0 -> "$waiting değişiklik gönderilmeyi bekliyor"
                                else -> status
                            }
                            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        AppIconButton(R.drawable.ic_sync, "Şimdi senkronize et") {
                            scope.launch {
                                runCatching { app.sync.run() }
                                snackbar.showSnackbar(if (app.settings.isConfigured) app.settings.status.value else "Önce ayarlardan sunucuyu gir")
                            }
                        }
                        AppIconButton(R.drawable.ic_settings, "Ayarlar") { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                ExtendedFloatingActionButton({ startActivity(Intent(this, EditorActivity::class.java)) }) {
                    AppIcon(R.drawable.ic_add, null)
                    Text("Yeni iş", Modifier.padding(start = 8.dp))
                }
            },
        ) { insets ->
            Column(Modifier.padding(insets)) {
                val overdue = pending.orEmpty().filter { (it.remindAt ?: Long.MAX_VALUE) < now }
                PrimaryTabRow(tab, containerColor = Color.Transparent) {
                    for ((index, label) in listOf("Bekleyen" to pending?.size, "Geciken" to overdue.size, "Biten" to completed?.size).withIndex()) {
                        Tab(tab == index, { tab = index }, text = {
                            Text(label.first + (label.second?.takeIf { it > 0 }?.let { " $it" } ?: ""), maxLines = 1, autoSize = TextAutoSize.StepBased(9.sp, 14.sp))
                        }, unselectedContentColor = if (index == 1 && overdue.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                TextField(
                    search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp),
                    placeholder = { Text("İşlerde ara") }, singleLine = true, shape = RoundedCornerShape(28.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                    trailingIcon = { if (search.isNotEmpty()) AppIconButton(R.drawable.ic_close, "Aramayı temizle") { search = "" } },
                )
                val tasks = when (tab) { 0 -> pending; 1 -> pending?.let { overdue }; else -> completed } ?: return@Column
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    update?.let { item(key = "update") { Notice("Yeni sürüm hazır", it.notes ?: "Kayıtların aynen kalır.") { UpdateButton(it) } } }
                    if (missing > 0) item(key = "permissions") {
                        Notice("$missing izin eksik", "Verilmezse hatırlatmalar gecikebilir veya hiç çalmaz.") {
                            Button({ startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }) { Text("İzinleri ver") }
                        }
                    }
                    if (tasks.isEmpty()) item(key = "empty") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(painterResource(if (tab == 1) R.drawable.ic_check else R.drawable.ic_alarm), null, Modifier.size(56.dp), MaterialTheme.colorScheme.outline)
                            Text(
                                when { search.isNotBlank() -> "Sonuç yok"; tab == 0 -> "Bekleyen iş yok"; tab == 1 -> "Geciken iş yok"; else -> "Henüz biten iş yok" },
                                Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    for ((header, group) in tasks.groupBy { if (tab == 2) doneSection(it) else section(it, now) }) {
                        item(key = "h-$header") {
                            Text(
                                header, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall,
                                color = if (header == OVERDUE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(group, key = { it.id }) { task ->
                            TaskRow(task, task.id in withFiles, header == OVERDUE, Modifier.animateItem()) { toggle(task) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TaskRow(task: Task, hasFiles: Boolean, overdue: Boolean, modifier: Modifier, onToggle: () -> Unit) {
        val scope = rememberCoroutineScope()
        var menu by remember { mutableStateOf(false) }
        Surface(
            { startActivity(EditorActivity.editIntent(this, task.id)) }, modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) { Row(Modifier.padding(4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(task.done, { onToggle() })
            Column(Modifier.weight(1f)) {
                Text(
                    task.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null,
                )
                val detail = listOfNotNull(
                    if (task.done) task.completedAt?.let { "Bitti: ${formatWhen(it)}" } else task.remindAt?.let(::formatWhen),
                    task.note?.lineSequence()?.first(), if (hasFiles) "Ek var" else null,
                ).joinToString(" · ")
                if (detail.isNotEmpty()) Text(
                    detail, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.important) AppIcon(R.drawable.ic_important, "Önemli", MaterialTheme.colorScheme.error)
            if (!task.done) Box {
                AppIconButton(R.drawable.ic_alarm, "Ertele") { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    fun at(time: Long) { menu = false; scope.launch { app.repository.remindAt(task.id, time) } }
                    DropdownMenuItem({ Text("15 dk sonra") }, { at(minutesFromNow(15)) })
                    DropdownMenuItem({ Text("1 saat sonra") }, { at(minutesFromNow(60)) })
                    DropdownMenuItem({ Text("Yarın 09:00") }, { at(LocalDate.now().plusDays(1).atTime(TimeParser.MORNING).toMillis()) })
                    DropdownMenuItem({ Text("Tarih seç") }, { menu = false; pickDateTime(this@MainActivity, task.remindAt, ::at) })
                }
            }
        } }
    }

    @Composable
    private fun Notice(title: String, text: String, action: @Composable () -> Unit) = Surface(
        Modifier.fillMaxWidth(), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            action()
        }
    }

    private fun doneSection(task: Task): String {
        val day = (task.completedAt ?: task.updatedAt).toLocal().toLocalDate()
        val today = LocalDate.now()
        return when (day) {
            today -> "Bugün"
            today.minusDays(1) -> "Dün"
            else -> day.format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.forLanguageTag("tr")))
        }
    }

    private fun section(task: Task, now: Long): String {
        val at = task.remindAt ?: return "Tarihsiz"
        val today = LocalDate.now()
        return when {
            at < now -> OVERDUE
            at.toLocal().toLocalDate() == today -> "Bugün"
            at.toLocal().toLocalDate() == today.plusDays(1) -> "Yarın"
            else -> "Sonra"
        }
    }

    private companion object { const val OVERDUE = "Gecikmiş" }
}
