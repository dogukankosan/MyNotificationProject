package com.dogukan.isler

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Full-screen alarm for important tasks. The sound belongs to the notification and stops when that is dismissed. */
class AlarmActivity : BaseActivity() {
    private var taskId by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        taskId = intent.getStringExtra(Reminders.EXTRA_ID).orEmpty()
        setContent {
            var task by remember { mutableStateOf<Task?>(null) }
            LaunchedEffect(taskId) {
                task = app.dao.find(taskId)
                if (task == null || task!!.done || task!!.deleted) finish()
            }
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
                            Text(task?.remindAt?.let(::formatWhen).orEmpty(), style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(16.dp))
                            Text(task?.title.orEmpty(), style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center, maxLines = 6, overflow = TextOverflow.Ellipsis)
                            task?.note?.let {
                                Spacer(Modifier.height(12.dp))
                                Text(it, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Text("Ertele", style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
                            for ((minutes, label) in listOf(5 to "5 dk", 15 to "15 dk", 60 to "1 saat")) {
                                FilledTonalButton({ handle { app.repository.remindAt(it, minutesFromNow(minutes)) } }, Modifier.weight(1f).height(56.dp)) { Text(label) }
                            }
                        }
                        Button({ handle { app.repository.setDone(it, true) } }, Modifier.fillMaxWidth().height(72.dp)) {
                            Text("Tamamla", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        taskId = intent.getStringExtra(Reminders.EXTRA_ID).orEmpty()
    }

    private fun handle(action: suspend (String) -> Unit) {
        val id = taskId
        app.scope.launch { action(id) } // outlives this screen
        finish()
    }
}
