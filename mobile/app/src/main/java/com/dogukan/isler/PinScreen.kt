package com.dogukan.isler

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Covers [content] with the PIN screen while the app is locked. The content stays composed but undrawn,
 * so unsaved text and a photo returning from the camera are not lost.
 */
@Composable
fun Protected(required: Boolean = true, content: @Composable () -> Unit) {
    val lock = LocalContext.current.app.lock
    val activity = LocalActivity.current
    val locked = lock.locked.collectAsStateWithLifecycle().value && required
    Box(Modifier.fillMaxSize().drawWithContent { if (!locked) drawContent() }) { content() }
    // A window of its own also keeps touch, keyboard and screen readers away from what is underneath.
    if (locked) Dialog(
        { activity?.moveTaskToBack(true) },
        DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) { PinScreen(lock) }
}

@Composable
private fun PinScreen(lock: AppLock) = Surface(Modifier.fillMaxSize()) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var wait by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        lock.prepare()
        while (true) { wait = lock.secondsLeft(); delay(300) }
    }

    fun press(digit: Char) {
        if (busy || wait > 0 || pin.length == PinRules.LENGTH) return
        wrong = false
        pin += digit
        if (pin.length == PinRules.LENGTH) scope.launch {
            busy = true
            wrong = !lock.unlock(pin)
            wait = lock.secondsLeft()
            pin = ""
            busy = false
        }
    }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Text("Şifreni gir", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            repeat(PinRules.LENGTH) { index ->
                val color = MaterialTheme.colorScheme.primary
                Box(Modifier.size(16.dp).border(2.dp, color, CircleShape).then(if (index < pin.length) Modifier.background(color, CircleShape) else Modifier))
            }
        }
        Text(
            if (wait > 0) "Çok fazla yanlış deneme. $wait sn bekle." else if (wrong) "Şifre yanlış" else "",
            Modifier.padding(vertical = 16.dp), MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, minLines = 1,
        )
        for (row in listOf("123", "456", "789", " 0<")) Row(
            Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(12.dp),
        ) {
            for (key in row) {
                val modifier = Modifier.weight(1f).height(60.dp)
                when (key) {
                    ' ' -> Spacer(modifier)
                    '<' -> TextButton({ if (!busy) pin = pin.dropLast(1) }, modifier) { Text("Sil") }
                    else -> FilledTonalButton({ press(key) }, modifier, enabled = wait == 0) { Text("$key", style = MaterialTheme.typography.headlineSmall) }
                }
            }
        }
    }
}
