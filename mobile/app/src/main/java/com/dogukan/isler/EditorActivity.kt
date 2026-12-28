package com.dogukan.isler

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.UUID

/** Quick entry sheet. Also edits an existing task and receives text or files shared from other apps. */
class EditorActivity : BaseActivity() {
    private lateinit var form: EditorForm

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val restored = savedInstanceState?.getBundle("form")
        form = EditorForm(intent.getStringExtra(Reminders.EXTRA_ID))
        if (restored != null) form.restore(restored)
        setContent {
            AppTheme {
                // Adding a task shows nothing already saved, so quick entry, the widget and sharing stay fast.
                Protected(required = form.taskId != null) { Editor(form, isNewScreen = restored == null || !form.loaded) }
            }
        }
    }

    // The camera can push this app out of memory, so everything typed so far must survive that.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBundle("form", form.save())
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !form.saved) form.added.forEach { app.files.file(it.id).delete() }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Editor(form: EditorForm, isNewScreen: Boolean) {
        val scope = rememberCoroutineScope()
        val focus = remember { FocusRequester() }
        var cameraId by rememberSaveable { mutableStateOf("") }
        var showNote by rememberSaveable { mutableStateOf(false) }

        fun import(uris: List<Uri>) = scope.launch {
            form.importing++
            try {
                for (uri in uris) try {
                    form.added += app.files.import(uri)
                } catch (e: IOException) {
                    toast(e.message ?: "Dosya eklenemedi")
                }
            } finally {
                form.importing--
            }
        }

        val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (result.resultCode == Activity.RESULT_OK && heard != null) form.text = "${form.text} $heard".trim()
        }
        val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
            if (taken) form.added += app.files.draft(cameraId, "Fotoğraf ${formatWhen(System.currentTimeMillis())}.jpg", "image/jpeg")
            else app.files.file(cameraId).delete()
        }
        val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { import(it) }
        val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { import(it) }

        fun startVoice() = try {
            voice.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "15 dakika sonra…")
            )
        } catch (e: android.content.ActivityNotFoundException) {
            toast("Telefonda sesle yazma uygulaması yok")
        }

        LaunchedEffect(Unit) {
            if (isNewScreen) {
                if (form.taskId != null) {
                    val task = app.dao.find(form.taskId)
                    if (task == null || task.deleted) { finish(); return@LaunchedEffect }
                    form.load(task, app.dao.attachments(task.id))
                    showNote = task.note != null
                } else {
                    form.text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
                    val shared = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
                        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                    else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                    import(shared)
                    form.loaded = true
                    if (intent.action == ACTION_VOICE) { startVoice(); return@LaunchedEffect }
                }
            }
            if (form.taskId == null) focus.requestFocus()
        }

        fun save() {
            // Closing now would drop a file that is still being copied.
            if (form.importing > 0) { toast("Dosya ekleniyor, biraz bekle"); return }
            val (title, remindAt) = form.result() ?: run { toast("Ne yapılacak? Bir şey yaz"); return }
            form.saved = true
            val added = form.added
            // On the app scope: finishing this screen must not cancel the write.
            app.scope.launch {
                if (form.taskId == null) app.repository.create(title, form.note, remindAt, form.important, added)
                else app.repository.edit(form.taskId, title, form.note, remindAt, form.important, added, form.removed)
            }
            if (remindAt != null) toast("🔔 ${formatWhen(remindAt)}")
            finish()
        }

        fun finishWith(action: suspend (String) -> Unit) {
            form.taskId?.let { id -> app.scope.launch { action(id) } }
            finish()
        }

        Box(
            Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() }
                .statusBarsPadding().navigationBarsPadding().imePadding(),
            Alignment.BottomCenter,
        ) {
            Surface(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {},
                RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                // Only the fields scroll; the save button stays visible above the keyboard on any screen.
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) { Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        form.text, { form.text = it.replace('\n', ' ') }, Modifier.fillMaxWidth().focusRequester(focus),
                        placeholder = { Text("15 dk Cansu'nun PC'sine bak") }, maxLines = 4,
                        textStyle = MaterialTheme.typography.titleMedium,
                        trailingIcon = { AppIconButton(R.drawable.ic_mic, "Sesle yaz") { startVoice() } },
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions { save() },
                    )

                    val remindAt = form.remindAt()
                    if (remindAt != null) InputChip(
                        true, { form.choice = Choice.NONE }, { Text(formatWhen(remindAt), style = MaterialTheme.typography.titleSmall) },
                        leadingIcon = { AppIcon(R.drawable.ic_alarm, null) },
                        trailingIcon = { AppIcon(R.drawable.ic_close, "Hatırlatmayı kaldır") },
                    )

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val options = listOf<Pair<String, () -> Long>>(
                            "15 dk" to { minutesFromNow(15) }, "30 dk" to { minutesFromNow(30) }, "1 saat" to { minutesFromNow(60) },
                            "Öğlen" to { nextOccurrence(TimeParser.NOON) }, "Akşam" to { nextOccurrence(TimeParser.EVENING) },
                            "Yarın" to { LocalDateTime.now().toLocalDate().plusDays(1).atTime(TimeParser.MORNING).toMillis() },
                        )
                        for ((label, at) in options) FilterChip(false, { form.pick(at()) }, { Text(label) })
                        FilterChip(false, { pickDateTime(this@EditorActivity, form.remindAt(), form::pick) }, { Text("Tarih seç") })
                    }

                    if (showNote) OutlinedTextField(
                        form.note, { form.note = it.take(TaskRules.MAX_NOTE) }, Modifier.fillMaxWidth(), label = { Text("Not") }, maxLines = 6,
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                    )

                    val shown = form.existing.filter { it.id !in form.removed } + form.added
                    if (shown.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                        for (item in shown) AttachmentChip(item, onOpen = { scope.launch { open(item) } }) { form.remove(item) }
                    }

                    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
                        AppIconButton(R.drawable.ic_camera, "Fotoğraf çek") {
                            cameraId = UUID.randomUUID().toString()
                            camera.launch(app.files.uri(cameraId))
                        }
                        AppIconButton(R.drawable.ic_image, "Galeriden ekle") {
                            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }
                        AppIconButton(R.drawable.ic_file, "Dosya ekle") { documents.launch(arrayOf("*/*")) }
                        if (!showNote) TextButton({ showNote = true }) { Text("Not") }
                        Spacer(Modifier.weight(1f))
                        FilterChip(form.important, { form.important = !form.important }, { Text("Önemli") },
                            leadingIcon = { AppIcon(R.drawable.ic_important, null) })
                    }

                    }

                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        if (form.taskId != null) {
                            AppIconButton(R.drawable.ic_delete, "Sil", MaterialTheme.colorScheme.error) {
                                android.app.AlertDialog.Builder(this@EditorActivity).setMessage("Bu iş ve ekleri silinsin mi?")
                                    .setPositiveButton("Sil") { _, _ -> finishWith { app.repository.delete(it) } }
                                    .setNegativeButton("Vazgeç", null).show()
                            }
                            TextButton({ finishWith { app.repository.setDone(it, !form.done) } }) { Text(if (form.done) "Geri al" else "Tamamla") }
                        }
                        Button({ save() }, Modifier.weight(1f), enabled = form.importing == 0) { Text(if (form.importing > 0) "Dosya ekleniyor…" else "Kaydet") }
                    }
                }
            }
        }
    }

    @Composable
    private fun AttachmentChip(item: Attachment, onOpen: () -> Unit, onRemove: () -> Unit) = Surface(
        onOpen, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val thumbnail by produceState<Bitmap?>(null, item.id) {
                if (item.contentType.startsWith("image/")) value = withContext(Dispatchers.IO) { decodeThumbnail(app.files.file(item.id)) }
            }
            val image = thumbnail
            if (image != null) Image(image.asImageBitmap(), null, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            else AppIcon(R.drawable.ic_file, null)
            Text(item.fileName, Modifier.padding(start = 8.dp).size(width = 96.dp, height = 20.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            AppIconButton(R.drawable.ic_close, "${item.fileName} ekini kaldır", onClick = onRemove)
        }
    }

    private suspend fun open(item: Attachment) {
        try {
            app.sync.ensureLocal(item)
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(app.files.uri(item), item.contentType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: android.content.ActivityNotFoundException) {
            toast("Bu dosyayı açacak uygulama yok")
        } catch (e: Exception) {
            toast("Dosya indirilemedi, bağlantıyı kontrol et")
        }
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    companion object {
        const val ACTION_VOICE = "voice"
        fun editIntent(context: Context, taskId: String): Intent =
            Intent(context, EditorActivity::class.java).putExtra(Reminders.EXTRA_ID, taskId)
    }
}

private fun decodeThumbnail(file: File): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        val scale = maxOf(1, minOf(info.size.width, info.size.height) / 160)
        decoder.setTargetSampleSize(scale)
    }
}.getOrNull()

/** AUTO reads the time from the text; PICKED and NONE are explicit choices that the text no longer changes. */
enum class Choice { AUTO, PICKED, NONE }

class EditorForm(val taskId: String?) {
    var text by mutableStateOf("")
    var note by mutableStateOf("")
    var important by mutableStateOf(false)
    var choice by mutableStateOf(Choice.AUTO)
    var pickedAt by mutableStateOf(0L)
    var done by mutableStateOf(false)
    var existing by mutableStateOf(listOf<Attachment>())
    var added by mutableStateOf(listOf<Attachment>())
    var removed by mutableStateOf(listOf<String>())
    var importing by mutableStateOf(0)
    var loaded = false
    var saved = false

    fun load(task: Task, attachments: List<Attachment>) {
        text = task.title
        note = task.note.orEmpty()
        important = task.important
        done = task.done
        existing = attachments
        loaded = true
        if (task.remindAt != null) pick(task.remindAt) else choice = Choice.NONE
    }

    fun pick(at: Long) {
        pickedAt = at
        choice = Choice.PICKED
    }

    fun remove(item: Attachment) {
        if (item in added) added -= item else removed += item.id
    }

    fun remindAt(): Long? = when (choice) {
        Choice.AUTO -> TimeParser.parse(text, LocalDateTime.now()).at?.toMillis()
        Choice.PICKED -> pickedAt
        Choice.NONE -> null
    }

    /** Title and reminder to save, or null if there is nothing to save. */
    fun result(): Pair<String, Long?>? {
        if (text.isBlank()) return if (added.isEmpty()) null else added.first().fileName to remindAt()
        if (choice != Choice.AUTO) return text to remindAt()
        val parsed = TimeParser.parse(text, LocalDateTime.now())
        return parsed.title to parsed.at?.toMillis()
    }

    fun save() = Bundle().apply {
        putBoolean("loaded", loaded); putString("text", text); putString("note", note); putBoolean("important", important); putBoolean("done", done)
        putString("choice", choice.name); putLong("pickedAt", pickedAt)
        putStringArrayList("removed", ArrayList(removed))
        putAttachments("existing", existing); putAttachments("added", added)
    }

    fun restore(b: Bundle) {
        loaded = b.getBoolean("loaded"); text = b.getString("text").orEmpty(); note = b.getString("note").orEmpty()
        important = b.getBoolean("important"); done = b.getBoolean("done")
        choice = Choice.valueOf(b.getString("choice")!!); pickedAt = b.getLong("pickedAt")
        removed = b.getStringArrayList("removed").orEmpty()
        existing = b.getAttachments("existing"); added = b.getAttachments("added")
    }

    private fun Bundle.putAttachments(key: String, list: List<Attachment>) = putStringArrayList(
        key, ArrayList(list.flatMap { listOf(it.id, it.taskId, it.fileName, it.contentType, "${it.sizeBytes}", "${it.createdAt}", "${it.uploaded}") }),
    )

    private fun Bundle.getAttachments(key: String) = getStringArrayList(key).orEmpty().chunked(7)
        .map { Attachment(it[0], it[1], it[2], it[3], it[4].toLong(), it[5].toLong(), uploaded = it[6].toBoolean()) }
}
