/** The session sidebar, following DSH's desktop one: workspaces that expand into their sessions. */
package dev.dshcompanion

import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.net.InetAddress
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The open Session, or a place to choose one, with the sidebar sliding in from the left. */
@Composable
fun MainScreen(model: MainViewModel, sessionId: String?) {
    val drawer = rememberDrawerState(if (sessionId == null) DrawerValue.Open else DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val attention by model.app.attention.collectAsStateWithLifecycle()
    val link by model.app.link.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    val connected = link.link == Link.READY
    val showing = drawer.targetValue == DrawerValue.Open
    // Read again whenever the sidebar is shown: sessions change on the desktop.
    LaunchedEffect(connected, showing) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.refresh() } }
    LaunchedEffect(showing) { if (showing) focus.clearFocus() }
    // Opening a session, from here, a notification or "new session", closes the sidebar.
    var previous by rememberSaveable { mutableStateOf(sessionId) }
    LaunchedEffect(sessionId) {
        if (sessionId != previous) {
            previous = sessionId
            if (sessionId != null) drawer.close()
        }
    }

    val button = @Composable {
        SidebarButton(waiting = attention.approvals.values.count { it.sessionId != sessionId && it.parentSessionId != sessionId }) {
            scope.launch { drawer.open() }
        }
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(Modifier.fillMaxWidth(0.75f)) { Sidebar(model, sessionId) { scope.launch { drawer.close() } } }
        },
    ) {
        if (sessionId == null) NoSession(model, button) else ConversationScreen(model, sessionId, button)
    }
    // Declared last, so back closes the sidebar before anything behind it.
    BackHandler(showing) { scope.launch { drawer.close() } }
}

@Composable
private fun SidebarButton(waiting: Int, open: () -> Unit) = IconButton(onClick = open) {
    BadgedBox(badge = { if (waiting > 0) Badge { Text("$waiting") } }) {
        Icon(painterResource(R.drawable.ic_sidebar), "Open sidebar")
    }
}

@Composable
private fun Sidebar(model: MainViewModel, current: String?, close: () -> Unit) {
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val attention by model.app.attention.collectAsStateWithLifecycle()
    val link by model.app.link.collectAsStateWithLifecycle()
    val connection by model.app.connection.collectAsStateWithLifecycle()
    val creating by model.creating.collectAsStateWithLifecycle()
    val activity = LocalActivity.current as MainActivity
    val connected = link.link == Link.READY
    var archived by rememberSaveable { mutableStateOf(false) }
    // Groups the user opened or shut; otherwise the one holding the open session is expanded.
    var toggled by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var settings by rememberSaveable { mutableStateOf(false) }
    val computers by model.app.computers.collectAsStateWithLifecycle()
    val groups = groupSessions(sessions.items, sessions.workspaces, archived)

    fun show(id: String) {
        model.open(id)
        close()
    }

    Column(Modifier.fillMaxSize()) {
        Computers(model, connected)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            listOf("Workspaces", "Archived").forEachIndexed { index, label ->
                SegmentedButton(
                    selected = archived == (index == 1),
                    onClick = { archived = index == 1 },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    icon = {},
                ) { Text(label, maxLines = 1) }
            }
        }
        if (!connected) Banner(link.problem ?: "Connecting…")
        sessions.error?.takeIf { connected }?.let { Banner(it) }
        if (creating) Banner("Starting a session…")
        Notice(model)

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(attention.approvals.values.toList(), key = { "approval-${it.id}" }) { approval ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clickable { show(approval.parentSessionId ?: approval.sessionId) }) {
                    Text("Waiting for approval: ${approval.toolName}", Modifier.padding(12.dp), fontWeight = FontWeight.SemiBold)
                }
            }
            groups.forEach { group ->
                val key = "${if (archived) "a" else "w"}:${group.workspaceId.orEmpty()}"
                val holdsCurrent = group.sessions.any { it.id == current }
                val expanded = holdsCurrent != (key in toggled)
                item(key = key) {
                    Row(
                        Modifier.fillMaxWidth().clickable { toggled = if (key in toggled) toggled - key else toggled + key }
                            .heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            painterResource(if (expanded) R.drawable.ic_folder_open else R.drawable.ic_folder_closed),
                            if (expanded) "Collapse" else "Expand",
                        )
                        Text(group.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        if (!archived) IconButton(onClick = { model.create(group.workspaceId) }, enabled = connected && !creating) {
                            Icon(painterResource(R.drawable.ic_new_chat), "New session in ${group.title}", Modifier.size(18.dp))
                        }
                    }
                }
                if (expanded) items(group.sessions, key = { "$key/${it.id}" }) { session ->
                    val selected = session.id == current
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
                            .clickable { show(session.id) }.padding(start = 36.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    ) {
                        Text(session.title ?: "Untitled session", maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        val time = session.updatedAt?.let { runCatching { DateUtils.getRelativeTimeSpanString(Instant.parse(it).toEpochMilli()).toString() }.getOrNull() }
                        val status = if (connected) chipLabel(attention.statuses[session.id], true) else null
                        listOfNotNull(status, time).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (groups.isEmpty() && !sessions.loading) item {
                Text(if (archived) "No archived sessions." else "No sessions to show.", Modifier.padding(16.dp))
            }
        }

        HorizontalDivider()
        if (settings) Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Text("${connection?.url}\nSigned in as ${connection?.login}", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                if (computers.size <= 1) activity.stopListening()
                model.disconnect()
            }) { Text(if (computers.size <= 1) "Disconnect" else "Remove this computer") }
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("DSH Pocket", Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleSmall)
            IconButton(onClick = { model.app.retryNow(); model.refresh() }) {
                if (sessions.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(painterResource(R.drawable.ic_refresh), "Refresh")
            }
            IconButton(onClick = { settings = !settings }) { Icon(painterResource(R.drawable.ic_settings), "Settings") }
        }
    }
}

/** The computer's Tailscale name. An address typed as an IP is looked up, and stays an IP without MagicDNS. */
@Composable
private fun computerName(url: String, lookUp: Boolean): String {
    val host = Uri.parse(url).host.orEmpty()
    val name by produceState(tailnetName(host) ?: host, host, lookUp) {
        if (lookUp && tailnetName(host) == null) withContext(Dispatchers.IO) {
            runCatching { tailnetName(InetAddress.getByName(host).canonicalHostName) }.getOrNull()
        }?.let { value = it }
    }
    return name
}

private val online = Color(0xFF22C55E)
private val offline = Color(0xFFEF4444)

@Composable
private fun Dot(color: Color) = Box(Modifier.size(8.dp).background(color, CircleShape))

/** Which computer this phone is talking to. Tapping it switches to another, or adds one. */
@Composable
private fun Computers(model: MainViewModel, connected: Boolean) {
    val current by model.app.connection.collectAsStateWithLifecycle()
    val computers by model.app.computers.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val name = computerName(current?.url.orEmpty(), connected)
    Box(Modifier.padding(horizontal = 4.dp)) {
        Row(
            Modifier.clip(MaterialTheme.shapes.small).clickable(onClickLabel = "Switch computer") { open = true }
                .heightIn(min = 40.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Dot(if (connected) online else offline)
            Text(if (connected) name else "No connected device", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            Text("▾", style = MaterialTheme.typography.labelSmall)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            computers.forEach { computer ->
                val inUse = computer.hostId == current?.hostId
                // Null while asking. The others are asked each time the menu opens.
                val answers by produceState<Boolean?>(null, computer) { if (!inUse) value = model.app.reachable(computer) }
                val up = if (inUse) connected else answers
                val label = computerName(computer.url, up == true)
                DropdownMenuItem(
                    text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Dot(when (up) { true -> online; false -> offline; null -> MaterialTheme.colorScheme.outline }) },
                    trailingIcon = if (inUse) { { Text("✓") } } else null,
                    onClick = { open = false; model.switchTo(computer) },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Add a computer…") }, onClick = { open = false; model.addComputer(true) })
        }
    }
}
