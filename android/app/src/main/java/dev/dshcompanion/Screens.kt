package dev.dshcompanion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.LifecycleEventObserver
import org.json.JSONArray
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import java.io.File
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.material3.InputChip
import androidx.compose.foundation.horizontalScroll
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import android.net.Uri
import android.content.ActivityNotFoundException

private val page = Modifier.fillMaxSize().safeDrawingPadding().imePadding()

/** Disconnection is never shown as failure: without a live link the state is simply unknown. */
fun chipLabel(status: SessionStatus?, connected: Boolean): String? = if (!connected) "Status unknown" else when (status?.state) {
    "running" -> "Running"
    "awaiting-approval" -> "Waiting for approval"
    "awaiting-question" -> "Waiting on desktop"
    "failed" -> "Failed"
    else -> null
}

@Composable
fun Banner(text: String) = Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun Notice(model: MainViewModel) {
    val notice by model.notice.collectAsStateWithLifecycle()
    notice?.let {
        Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().clickable { model.say(null) }) {
            Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

@Composable
fun SetupScreen(model: MainViewModel, another: Boolean) {
    BackHandler(another) { model.addComputer(false) }
    val busy by model.connecting.collectAsStateWithLifecycle()
    var url by rememberSaveable { mutableStateOf("") }
    Column(page.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(if (another) "Add a computer" else "Connect to your desktop", style = MaterialTheme.typography.headlineMedium)
        Text("Turn on Tailscale, signed in to the same account as the desktop, then enter the desktop's companion address: its tailnet name or its Tailscale IP, with the port.")
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Address") },
            placeholder = { Text("https://name.tailnet.ts.net:8443") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { model.connect(url) }),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { model.connect(url) }, enabled = !busy && url.isNotBlank()) { Text(if (busy) "Connecting…" else "Connect") }
            if (another) TextButton(onClick = { model.addComputer(false) }) { Text("Cancel") }
        }
        Notice(model)
    }
}

/** Shown until a Session is chosen from the sidebar. */
@Composable
fun NoSession(model: MainViewModel, sidebar: @Composable () -> Unit) = Column(page) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { sidebar() }
    Notice(model)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Open the sidebar to choose or start a session.", Modifier.padding(24.dp)) }
}

@Composable
fun ConversationScreen(model: MainViewModel, sessionId: String, sidebar: @Composable () -> Unit) {
    val conversation by model.conversation.collectAsStateWithLifecycle()
    val attention by model.app.attention.collectAsStateWithLifecycle()
    val link by model.app.link.collectAsStateWithLifecycle()
    val outbox by model.app.outbox.collectAsStateWithLifecycle()
    val deciding by model.app.deciding.collectAsStateWithLifecycle()
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(sessionId) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.follow(sessionId) } }
    // Read again on reconnect, and on return, since the desktop may have changed them.
    val online = link.link == Link.READY
    LaunchedEffect(sessionId, online) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.loadSettings(sessionId) } }

    val current = conversation?.takeIf { it.sessionId == sessionId } ?: return
    val transcript = current.transcript
    val session = sessions.items.find { it.id == sessionId }
    val connected = current.connected && link.link == Link.READY
    val approvals = attention.approvals.values.filter { it.sessionId == sessionId || it.parentSessionId == sessionId }
    val results = transcript.items.filterIsInstance<Item.ToolResult>().associateBy { it.callId }
    val rows = transcript.items.filterNot { it is Item.ToolResult }
    val sent = transcript.items.mapNotNullTo(HashSet()) { (it as? Item.User)?.requestId }
    val mine = outbox.filter { it.sessionId == sessionId && it.requestId !in sent }

    // A new session gets its title from the desktop after its first message.
    LaunchedEffect(sessionId, rows.size) { if (session?.title == null) model.refresh() }

    Column(page) {
        Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            sidebar()
            Text(session?.title ?: "Session", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            val status = attention.statuses[sessionId] ?: transcript.status
            chipLabel(status, connected)?.let { AssistChip(onClick = {}, label = { Text(it) }) }
        }
        if (!connected) Banner(current.error ?: link.problem ?: "Connecting…")
        Notice(model)

        // Newest at the bottom: the list is laid out in reverse.
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
            item(key = "end") { Spacer(Modifier.height(4.dp)) }
            items(mine.reversed(), key = { it.requestId }) { Pending(model, it) }
            items(transcript.live.entries.toList().reversed(), key = { "live-${it.key}" }) { Bubble(it.value, mine = false) }
            items(rows.reversed(), key = { it.seq }) { item ->
                when (item) {
                    is Item.User -> {
                        val context = LocalContext.current
                        val previews = remember(item.requestId, item.attachments) { savedPreviews(context, item.requestId, item.attachments) }
                        UserBubble(item.text, previews)
                    }
                    is Item.Assistant -> Bubble(if (item.interrupted) "${item.text}\n(interrupted)" else item.text, mine = false)
                    is Item.ToolCall -> Tool(item, results[item.callId])
                    is Item.Status -> if (item.state == "failed") Failure(item.errorMessage ?: "The Agent failed.") else Note("Stopped")
                    is Item.ToolResult -> Unit
                }
            }
            if (transcript.hasMore) item(key = "older") {
                TextButton(onClick = model::loadOlder, enabled = !current.loadingOlder, modifier = Modifier.fillMaxWidth()) {
                    Text(if (current.loadingOlder) "Loading…" else "Load earlier messages")
                }
            }
        }

        approvals.firstOrNull()?.let { ApprovalDock(model, it, approvals.size, it.id in deciding, connected = link.link == Link.READY) }
        Composer(model, sessionId, enabled = session?.archived != true, archived = session?.archived == true, connected = connected) { text, attachments ->
            model.app.submit(sessionId, text, attachments)
        }
    }
}

/** A borderless selector, like the ones in DSH's composer toolbar. */
@Composable
private fun Selector(label: String, enabled: Boolean, modifier: Modifier = Modifier, open: () -> Unit) =
    TextButton(onClick = open, enabled = enabled, modifier = modifier, contentPadding = PaddingValues(horizontal = 6.dp)) {
        Text("$label ▾", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }

@Composable
private fun PermissionSelector(model: MainViewModel, settings: Settings, enabled: Boolean) {
    var open by rememberSaveable(settings.sessionId) { mutableStateOf(false) }
    val current = settings.current.permission ?: return
    Selector(settings.permissions.find { it.value == current }?.name ?: current, enabled) { open = true }
    if (open) Picker("Permissions for this session", { open = false }) {
        items(settings.permissions) { option ->
            Choice(option.name, option.description, selected = option.value == current) {
                model.setPermission(settings.sessionId, option.value)
                open = false
            }
        }
    }
}

@Composable
private fun ModelSelector(model: MainViewModel, settings: Settings, enabled: Boolean) {
    var picking by rememberSaveable(settings.sessionId) { mutableStateOf<String?>(null) }
    val chosen = settings.current.model
    val active = settings.models.find { it.provider == chosen.provider && it.id == chosen.model }
    val effort = active?.efforts?.find { it.id == chosen.effort }?.name
    Selector(listOfNotNull(active?.name ?: chosen.model, effort).joinToString(" · "), enabled) { picking = "model" }

    fun close() {
        picking = null
    }
    when (picking) {
        "model" -> Picker("Model", ::close) {
            settings.models.groupBy { it.providerName }.forEach { (provider, models) ->
                item { Text(provider, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge) }
                items(models) { option ->
                    Choice(option.name, null, selected = option == active) {
                        model.setModel(settings.sessionId, ModelChoice(option.provider, option.id, null))
                        // Models with reasoning levels go on to ask for one.
                        picking = if (option.efforts.isEmpty()) null else "effort:${option.provider}/${option.id}"
                    }
                }
            }
        }
        null -> Unit
        else -> {
            val target = settings.models.find { "effort:${it.provider}/${it.id}" == picking }
            if (target != null) Picker("Reasoning for ${target.name}", ::close) {
                items(listOf(null) + target.efforts) { option ->
                    Choice(option?.name ?: "Model default", null, selected = target == active && option?.id == chosen.effort) {
                        model.setModel(settings.sessionId, ModelChoice(target.provider, target.id, option?.id))
                        close()
                    }
                }
            }
        }
    }
}

@Composable
private fun Picker(title: String, close: () -> Unit, content: LazyListScope.() -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(title) },
    text = { LazyColumn(content = content) },
    confirmButton = { TextButton(onClick = close) { Text("Close") } },
)

@Composable
private fun Choice(name: String, description: String?, selected: Boolean, pick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = pick).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    RadioButton(selected = selected, onClick = null)
    Column {
        Text(name)
        description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Bubble(text: String, mine: Boolean) = Row(
    Modifier.fillMaxWidth().padding(start = if (mine) 48.dp else 12.dp, end = 12.dp),
    horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        SelectionContainer { Text(text, Modifier.padding(12.dp)) }
    }
}

/** Photos and videos show as thumbnails; anything without one, by name. */
@Composable
private fun UserBubble(text: String, attachments: List<Preview>) {
    val pictured = attachments.filter { it.file != null }
    val named = attachments.filter { it.file == null }.map { it.name }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (pictured.isNotEmpty()) Row(
            Modifier.padding(start = 48.dp, end = 12.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) { pictured.forEach { Thumbnail(it, 96.dp) } }
        val words = withAttachments(text, named)
        if (words.isNotEmpty()) Bubble(words, mine = true)
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium)

@Composable
private fun Failure(message: String) = Card(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
) {
    SelectionContainer { Text("Failed: $message", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer) }
}

@Composable
private fun Tool(call: Item.ToolCall, result: Item.ToolResult?) {
    var expanded by rememberSaveable(call.seq) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 4.dp)) {
        val state = when {
            result == null -> "…"
            result.isError -> "failed"
            else -> "done"
        }
        Text("${call.name} · $state", style = MaterialTheme.typography.labelLarge, color = if (result?.isError == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Text(
            if (expanded && call.truncated) "${call.detail}\n(truncated)" else call.detail,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        result?.errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = if (expanded) Int.MAX_VALUE else 3) }
    }
}

@Composable
private fun Pending(model: MainViewModel, prompt: Outgoing) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
    UserBubble(prompt.text, prompt.attachments.map(::preview))
    val label = when (prompt.state) {
        "accepted" -> "Queued on desktop"
        "failed" -> "Not sent: ${prompt.error}"
        else -> if (prompt.retryCount == 0 && prompt.attachments.any { it.receiptId == null }) {
            "Uploading ${prompt.attachments.count { it.receiptId != null } + 1} of ${prompt.attachments.size}…"
        } else if (prompt.retryCount == 0) "Sending…" else "Waiting to send (try ${prompt.retryCount + 1})"
    }
    Text(label, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
    if (prompt.state != "accepted") Row {
        if (prompt.state == "failed") TextButton(onClick = { model.app.retry(prompt.requestId) }) { Text("Retry") }
        TextButton(onClick = { model.app.discard(prompt.requestId) }) { Text("Discard") }
    }
}

/** Fixed above the composer so it cannot scroll away. */
@Composable
private fun ApprovalDock(model: MainViewModel, approval: Approval, count: Int, sent: Boolean, connected: Boolean) = Surface(
    color = MaterialTheme.colorScheme.tertiaryContainer,
    modifier = Modifier.fillMaxWidth(),
) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Approve ${approval.toolName}?" + if (count > 1) " (1 of $count)" else "", fontWeight = FontWeight.SemiBold)
        approval.reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        approval.detail?.let {
            SelectionContainer {
                Text(
                    if (approval.detailTruncated) "$it\n(truncated: see the desktop for the rest)" else it,
                    Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        when {
            !connected -> Text("Disconnected. Answer on the desktop or wait to reconnect.")
            else -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { model.decide(approval.id, "reject") }, enabled = !sent) { Text("Reject") }
                Button(onClick = { model.decide(approval.id, "allow-once") }, enabled = !sent) { Text("Allow once") }
                if (sent) Text("Sent, waiting for desktop", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun withAttachments(text: String, names: List<String>) =
    (names.map { "📎 $it" } + listOfNotNull(text.takeIf { it.isNotEmpty() })).joinToString("\n")

private fun sizeLabel(bytes: Long) = if (bytes >= 1_048_576) "%.1f MB".format(bytes / 1_048_576.0) else "${(bytes + 1023) / 1024} KB"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Composer(
    model: MainViewModel,
    sessionId: String,
    enabled: Boolean,
    archived: Boolean,
    connected: Boolean,
    send: (String, List<Attachment>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(sessionId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val voice = remember(sessionId) { VoiceInput(scope) }
    var speechUnready by remember { mutableStateOf(false) }
    var speech by remember { mutableStateOf<Speech?>(null) }
    val loaded by model.settings.collectAsStateWithLifecycle()
    val settings = loaded?.takeIf { it.sessionId == sessionId }
    val owner = LocalLifecycleOwner.current
    // Saved, because Android may drop the activity while the camera or a picker is open.
    var saved by rememberSaveable(sessionId) { mutableStateOf("[]") }
    var photo by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var photoRaw by rememberSaveable { mutableStateOf(false) }
    var mediaRaw by rememberSaveable { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    val attached = JSONArray(saved).let { list -> (0 until list.length()).map { Attachment.from(list.getJSONObject(it)) } }

    fun keep(items: List<Attachment>) {
        saved = JSONArray(items.map { it.toJson() }).toString()
    }

    fun add(items: List<Attachment>) {
        val current = JSONArray(saved)
        val all = (0 until current.length()).map { Attachment.from(current.getJSONObject(it)) } + items
        if (all.size > 20) model.say("At most 20 attachments per message.")
        keep(all.take(20))
    }

    fun <T> prepare(sources: List<T>, read: suspend (T) -> Attachment) {
        if (sources.isEmpty()) return
        reading = true
        scope.launch {
            for (source in sources) {
                try {
                    add(listOf(read(source)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    model.say(e.message ?: "That file could not be read.")
                }
            }
            reading = false
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo?.let(::File)
        photo = null
        if (file != null && taken && file.length() > 0) {
            prepare(listOf(file)) { photoAttachment(context, it, photoRaw) }
        } else file?.delete()
    }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        prepare(uris) { mediaAttachment(context, it, mediaRaw) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        prepare(uris) { withContext(Dispatchers.IO) { copyAttachment(context, it, asImage = false) } }
    }

    fun insertAtCursor(text: String) {
        val value = draft.text.replaceRange(draft.selection.min, draft.selection.max, text).take(32_768)
        draft = TextFieldValue(value, TextRange((draft.selection.min + text.length).coerceAtMost(value.length)))
    }

    fun record() {
        val api = model.app.api ?: return
        val status = speech ?: return
        // The transcript belongs where the cursor was, if the draft is still as it was.
        val before = draft
        voice.start(api, status.maxSeconds, status.waking) { text ->
            if (draft.text != before.text) false else {
                draft = before
                insertAtCursor(text)
                true
            }
        }
    }

    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (voice.phase != VoicePhase.REQUESTING) return@rememberLauncherForActivityResult
        if (granted) record() else voice.feedback("Microphone access is disabled. Allow it in this app's system settings.")
    }

    fun dictate() {
        val api = model.app.api ?: return
        voice.requesting()
        scope.launch {
            try {
                val status = api.speech()
                if (voice.phase != VoicePhase.REQUESTING) return@launch
                speech = status
                if (!status.available) {
                    voice.cancel()
                    speechUnready = true
                } else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    record()
                } else microphone.launch(Manifest.permission.RECORD_AUDIO)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                voice.feedback(describe(e))
            }
        }
    }

    BackHandler(voice.active) { voice.cancel() }
    // Leaving the screen or the app discards a recording; a transcription under way carries on.
    DisposableEffect(voice, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && voice.phase == VoicePhase.RECORDING) voice.cancel()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            voice.cancel()
        }
    }
    if (speechUnready) AlertDialog(
        onDismissRequest = { speechUnready = false },
        title = { Text("Speech recognition is not ready") },
        text = { Text("Open the voice plugin details on the desktop to check recognition status, preparation progress, or errors.") },
        confirmButton = { TextButton(onClick = { speechUnready = false }) { Text("Later") } },
    )

    fun launch(action: () -> Unit) {
        menu = false
        try {
            action()
        } catch (e: ActivityNotFoundException) {
            model.say("No app on this phone can do that.")
        }
    }

    if (attached.isNotEmpty() || reading) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        attached.forEach { item ->
            InputChip(
                selected = false,
                onClick = { File(item.path).delete(); keep(attached - item) },
                label = { Text("${item.name} · ${sizeLabel(item.size)}  ✕", maxLines = 1) },
                avatar = preview(item).takeIf { it.file != null }?.let { picture -> { Thumbnail(picture, 24.dp) } },
            )
        }
        if (reading) Text("Preparing…", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.labelMedium)
    }
    // One card, as on the desktop: the text above, the controls below it.
    Surface(
        Modifier.fillMaxWidth().padding(8.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            TextField(
                value = draft,
                onValueChange = { if (it.text.length <= 32_768) draft = it },
                enabled = enabled,
                placeholder = { Text(if (archived) "Restore this Session on the desktop first" else "Message") },
                maxLines = 6,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val usable = enabled && connected && settings?.saving == false
                if (voice.active) {
                    VoiceBar(voice, Modifier.weight(1f), insertPending = { insertAtCursor(voice.takePending()) }, again = ::dictate)
                } else {
                    OutlinedIconButton(
                        onClick = { menu = true },
                        enabled = enabled,
                        modifier = Modifier.size(36.dp).semantics { contentDescription = "Attach file" },
                    ) { Icon(painterResource(R.drawable.ic_paperclip), null) }
                    settings?.let { PermissionSelector(model, it, usable) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        settings?.let { ModelSelector(model, it, usable) }
                    }
                    IconButton(onClick = ::dictate, enabled = enabled && connected, modifier = Modifier.size(36.dp)) {
                        Icon(painterResource(R.drawable.ic_mic), "Dictate")
                    }
                }
                FilledIconButton(
                    onClick = { send(draft.text, attached); draft = TextFieldValue(); saved = "[]" },
                    enabled = enabled && !reading && !voice.active && (draft.text.isNotBlank() || attached.isNotEmpty()),
                    modifier = Modifier.size(36.dp),
                ) { Icon(painterResource(R.drawable.ic_send), "Send") }
            }
        }
    }
    if (menu) ModalBottomSheet(onDismissRequest = { menu = false }) {
        AttachRow("Take photo", raw = photoRaw, onRaw = { photoRaw = it }) {
            launch {
                val (file, uri) = cameraTarget(context)
                photo = file.path
                camera.launch(uri)
            }
        }
        AttachRow("Photos and videos", raw = mediaRaw, onRaw = { mediaRaw = it }) {
            launch { media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        }
        AttachRow("Files") { launch { files.launch(arrayOf("*/*")) } }
        Spacer(Modifier.height(16.dp))
    }
}

/** A source of attachments, with the Raw / Compressed choice where it applies. */
@Composable
private fun AttachRow(label: String, raw: Boolean? = null, onRaw: (Boolean) -> Unit = {}, pick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = pick).heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    if (raw != null) SingleChoiceSegmentedButtonRow {
        listOf(false to "Compressed", true to "Raw").forEachIndexed { index, (value, name) ->
            SegmentedButton(
                selected = raw == value,
                onClick = { onRaw(value) },
                shape = SegmentedButtonDefaults.itemShape(index, 2),
                icon = {},
            ) { Text(name, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
        }
    }
}
