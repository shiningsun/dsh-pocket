/** Public DTOs of the companion API (docs/API_PROTOCOL.md) and their parsing. Pure Kotlin. */
package dev.dshcompanion

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

data class Session(
    val id: String,
    val title: String?,
    val cwd: String?,
    val updatedAt: String?,
    val running: Boolean,
    val archived: Boolean,
)

data class Workspace(val id: String, val title: String, val path: String, val sessionIds: Set<String> = emptySet())

/** A sidebar folder; a null workspace holds the sessions that belong to none. */
data class SessionGroup(val workspaceId: String?, val title: String, val sessions: List<Session>)

/**
 * Workspaces in the desktop's order, then the rest. The live view keeps empty folders so a session
 * can be started in them; the archived view lists only folders that hold something.
 */
fun groupSessions(sessions: List<Session>, workspaces: List<Workspace>, archived: Boolean): List<SessionGroup> {
    val shown = sessions.filter { it.archived == archived }
    val owned = workspaces.flatMapTo(HashSet()) { it.sessionIds }
    val groups = workspaces.map { workspace -> SessionGroup(workspace.id, workspace.title, shown.filter { it.id in workspace.sessionIds }) } +
        SessionGroup(null, "No workspace", shown.filter { it.id !in owned })
    return if (archived) groups.filter { it.sessions.isNotEmpty() } else groups
}

fun parseWorkspaces(json: JSONObject): List<Workspace> = json.optJSONArray("items").objects().mapNotNull {
    Workspace(
        it.text("workspaceId") ?: return@mapNotNull null, it.optString("title"), it.optString("path"),
        it.optJSONArray("sessionIds")?.let { ids -> (0 until ids.length()).mapTo(HashSet()) { index -> ids.getString(index) } }.orEmpty(),
    )
}

data class Effort(val id: String, val name: String)

data class Model(val provider: String, val providerName: String, val id: String, val name: String, val efforts: List<Effort>)

data class ModelChoice(val provider: String, val model: String, val effort: String?)

data class Permission(val value: String, val name: String, val description: String?)

data class SessionSettings(val model: ModelChoice, val permission: String?)

fun parseModels(json: JSONObject): List<Model> = json.optJSONArray("groups").objects().flatMap { group ->
    group.optJSONArray("models").objects().map { model ->
        val efforts = model.optJSONArray("efforts").objects().map { Effort(it.optString("id"), it.optString("name")) }
        Model(group.optString("provider"), group.optString("name"), model.optString("model"), model.optString("name"), efforts)
    }
}

/** Labels for DSH's standard presets, used where the desktop configures none of its own. */
private val standardPresets = mapOf(
    "read-only" to ("Read only" to "Can read. Asks before doing more."),
    "workspace-write" to ("Workspace write" to "Can edit the workspace. Asks before doing more."),
    "danger-full-access" to ("Full access" to "No sandbox. Runs commands without asking."),
)

fun parsePermissions(json: JSONObject): List<Permission> = json.optJSONArray("options").objects().map {
    val value = it.optString("value")
    val name = it.text("name")
    val standard = standardPresets[value]?.takeIf { name == null || name == value }
    Permission(value, standard?.first ?: name ?: value, it.text("description") ?: standard?.second)
}

fun parseSettings(json: JSONObject): SessionSettings {
    val model = json.getJSONObject("model")
    return SessionSettings(
        ModelChoice(model.optString("provider"), model.optString("model"), model.text("reasoningEffort")),
        json.text("permission"),
    )
}

data class Speech(val available: Boolean, val waking: Boolean, val maxSeconds: Int)

sealed interface Item {
    val seq: Long

    data class User(override val seq: Long, val requestId: String?, val text: String, val attachments: List<String> = emptyList()) : Item
    data class Assistant(override val seq: Long, val text: String, val interrupted: Boolean) : Item
    data class ToolCall(override val seq: Long, val callId: String, val name: String, val detail: String, val truncated: Boolean) : Item
    data class ToolResult(override val seq: Long, val callId: String, val isError: Boolean, val errorText: String?) : Item
    data class Status(override val seq: Long, val state: String, val errorMessage: String?) : Item
}

data class Page(val items: List<Item>, val hasMore: Boolean, val oldestSeq: Long?)

data class Approval(
    val id: String,
    val sessionId: String,
    val parentSessionId: String?,
    val toolName: String,
    val callId: String?,
    val reason: String?,
    val detail: String?,
    val detailTruncated: Boolean,
)

data class SessionStatus(val sessionId: String, val state: String, val errorMessage: String?)

/** `optString` turns JSON null into the text "null", so absent and null are handled here. */
fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name)

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

fun parseSessions(json: JSONObject): List<Session> = json.optJSONArray("items").objects().mapNotNull {
    Session(
        id = it.text("sessionId") ?: return@mapNotNull null,
        title = it.text("title"),
        cwd = it.text("cwd"),
        updatedAt = it.text("updatedAt"),
        running = it.optBoolean("running"),
        archived = it.optBoolean("archived"),
    )
}

/** Unknown kinds are skipped, so a newer desktop cannot break rendering. */
fun parseItem(json: JSONObject): Item? {
    val seq = json.optLong("seq", -1)
    if (seq < 0) return null
    return when (json.text("kind")) {
        "user-message" -> Item.User(
            seq, json.text("requestId"), json.optString("text"),
            json.optJSONArray("attachments").objects().map { it.text("name") ?: it.optString("type") },
        )
        "assistant-message" -> Item.Assistant(seq, json.optString("text"), json.text("state") == "interrupted")
        "tool-call" -> Item.ToolCall(seq, json.optString("callId"), json.optString("toolName"), json.optString("detail"), json.optBoolean("truncated"))
        "tool-result" -> Item.ToolResult(seq, json.optString("callId"), json.optBoolean("isError"), json.text("errorText"))
        "status" -> Item.Status(seq, json.optString("state"), json.text("errorMessage"))
        else -> null
    }
}

fun parsePage(json: JSONObject) = Page(
    items = json.optJSONArray("items").objects().mapNotNull(::parseItem),
    hasMore = json.optBoolean("hasMore"),
    oldestSeq = if (json.isNull("oldestSeq")) null else json.optLong("oldestSeq"),
)

fun parseApproval(json: JSONObject): Approval? = Approval(
    id = json.text("approvalId") ?: return null,
    sessionId = json.text("sessionId") ?: return null,
    parentSessionId = json.text("parentSessionId"),
    toolName = json.optString("toolName"),
    callId = json.text("callId"),
    reason = json.text("reason"),
    detail = json.text("detail"),
    detailTruncated = json.optBoolean("detailTruncated"),
)

fun parseStatus(json: JSONObject): SessionStatus? = SessionStatus(
    sessionId = json.text("sessionId") ?: return null,
    state = json.text("state") ?: return null,
    errorMessage = json.text("errorMessage"),
)

/** What the Host event stream says needs attention. */
data class Attention(
    val approvals: Map<String, Approval> = emptyMap(),
    val statuses: Map<String, SessionStatus> = emptyMap(),
) {
    fun apply(event: String, data: JSONObject): Attention = when (event) {
        "attention" -> Attention(
            data.optJSONArray("approvals").objects().mapNotNull(::parseApproval).associateBy { it.id },
            data.optJSONArray("sessions").objects().mapNotNull(::parseStatus).associateBy { it.sessionId },
        )
        "approval-requested" -> parseApproval(data)?.let { copy(approvals = approvals + (it.id to it)) } ?: this
        "approval-resolved" -> data.text("approvalId")?.let { copy(approvals = approvals - it) } ?: this
        "session-status" -> parseStatus(data)?.let { copy(statuses = statuses + (it.sessionId to it)) } ?: this
        else -> this
    }
}

private val TAILSCALE_IP = Regex("""100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])(\.(25[0-5]|2[0-4]\d|1?\d?\d)){2}""")

fun isTailscaleIp(host: String): Boolean = TAILSCALE_IP.matches(host)

/**
 * A tailnet name is reached over HTTPS through Serve. A Tailscale IP is reached over plain HTTP,
 * which the tailnet itself encrypts; no other address may go unencrypted.
 */
fun normalizeBaseUrl(input: String, allowLoopback: Boolean): String? {
    var raw = input.trim().trimEnd('/')
    if (raw.isEmpty()) return null
    if ("://" !in raw) raw = "https://$raw"
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.userInfo != null || uri.query != null || uri.fragment != null || !uri.path.isNullOrEmpty()) return null
    if (isTailscaleIp(host)) return "http://$host:${if (uri.port == -1) 8443 else uri.port}"
    val secure = uri.scheme == "https" && host.endsWith(".ts.net")
    val loopback = allowLoopback && uri.scheme == "http" && host == "127.0.0.1"
    if (!secure && !loopback) return null
    return "${uri.scheme}://$host${if (uri.port == -1) "" else ":${uri.port}"}"
}

/** A computer's short Tailscale name from its full one, or null for anything else. */
fun tailnetName(host: String): String? = host.trimEnd('.').takeIf { it.endsWith(".ts.net", ignoreCase = true) }?.substringBefore('.')

/** The list with [computer] added, or put in place of the entry for the same computer or address. */
fun List<Connection>.including(computer: Connection): List<Connection> {
    fun same(other: Connection) = other.hostId == computer.hostId || other.url == computer.url
    val at = indexOfFirst(::same).let { if (it < 0) size else it }
    return filterNot(::same).toMutableList().apply { add(at, computer) }
}
