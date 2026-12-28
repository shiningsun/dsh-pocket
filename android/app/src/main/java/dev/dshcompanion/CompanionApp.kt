/** Process-wide state shared by the screens, the event service and notification actions. */
package dev.dshcompanion

import android.app.Application
import kotlinx.coroutines.withContext
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class Link { CONNECTING, READY, DEGRADED, ACCESS_DENIED, WRONG_HOST }

data class LinkState(val link: Link = Link.CONNECTING, val problem: String? = null)

class CompanionApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: Store
    lateinit var notifier: Notifier
        private set

    private val _connection = MutableStateFlow<Connection?>(null)
    val connection = _connection.asStateFlow()
    private val _computers = MutableStateFlow<List<Connection>>(emptyList())
    val computers = _computers.asStateFlow()
    private val _link = MutableStateFlow(LinkState())
    val link = _link.asStateFlow()
    private val _attention = MutableStateFlow(Attention())
    val attention = _attention.asStateFlow()
    private val _outbox = MutableStateFlow<List<Outgoing>>(emptyList())
    val outbox = _outbox.asStateFlow()
    /** Approvals answered from this phone and not yet confirmed by the Host. */
    private val _deciding = MutableStateFlow<Set<String>>(emptySet())
    val deciding = _deciding.asStateFlow()

    var api: Api? = null
        private set

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val outboxWake = Channel<Unit>(Channel.CONFLATED)

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        notifier = Notifier(this)
        _connection.value = store.connection
        _computers.value = store.computers
        api = _connection.value?.let { Api(it.url, ::vpnActive) }
        _outbox.value = store.loadOutbox()
        pruneThumbnails(this)
        removeStaleAttachments(this, _outbox.value.flatMap { it.attachments }.mapTo(HashSet()) { it.path })
        scope.launch { sendLoop() }
    }

    private fun vpnActive(): Boolean {
        val network = getSystemService(ConnectivityManager::class.java)
        return network.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    /** Verifies the address before anything is stored. */
    suspend fun connect(url: String) {
        val candidate = Api(url, ::vpnActive)
        val me = candidate.me()
        if (me.optInt("apiVersion") != 1) throw ApiException("unsupported", "The desktop speaks a different API version.", false)
        val value = Connection(url, me.getString("hostId"), me.optString("login"))
        remember(_computers.value.including(value))
        switchTo(value)
    }

    /** Only the computer in use is listened to, and only its queued messages are sent. */
    fun switchTo(computer: Connection?) {
        store.connection = computer
        if (api?.baseUrl != computer?.url) {
            api = computer?.let { Api(it.url, ::vpnActive) }
            _attention.value = Attention()
            _link.value = LinkState()
            _deciding.value = emptySet()
            // They belong to the computer being left, and could not be answered from here.
            notifier.cancelAll()
        }
        _connection.value = computer
        retryNow()
    }

    /** Forgets the computer in use and moves to another, if there is one. */
    fun disconnect() {
        val gone = _connection.value ?: return
        _outbox.value.filter { it.hostId == gone.hostId }.forEach(::deleteCopies)
        setOutbox(_outbox.value.filterNot { it.hostId == gone.hostId })
        val rest = _computers.value - gone
        remember(rest)
        switchTo(rest.firstOrNull())
        if (rest.isEmpty()) clearThumbnails(this)
    }

    private fun remember(computers: List<Connection>) {
        store.computers = computers
        _computers.value = computers
    }

    /** Whether a computer that is not in use answers right now. */
    suspend fun reachable(computer: Connection): Boolean = withTimeoutOrNull(6_000) {
        try {
            Api(computer.url, ::vpnActive).me().optString("hostId") == computer.hostId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    } == true

    /** Skip the current reconnect delay, for example when the app returns to the foreground. */
    fun retryNow() {
        wake.trySend(Unit)
        outboxWake.trySend(Unit)
    }

    /** Holds the Host event stream for as long as the caller (the foreground service) is alive. */
    suspend fun watch() {
        var backoff = 1_000L
        while (true) {
            val api = api ?: return
            val expected = _connection.value?.hostId ?: return
            try {
                _link.update { if (it.link == Link.READY) LinkState() else it }
                if (api.me().optString("hostId") != expected) {
                    lost(LinkState(Link.WRONG_HOST, "This address now reaches a different computer. Remove it and add it again."))
                } else {
                    api.events().collect { frame ->
                        backoff = 1_000L
                        if (api === this.api) onHostEvent(frame)
                    }
                }
            } catch (e: CancellationException) {
                if (api === this.api) lost(LinkState(Link.DEGRADED, "Not listening for updates."))
                throw e
            } catch (e: Exception) {
                val denied = e is ApiException && (e.status == 401 || e.status == 403)
                if (api === this.api) lost(LinkState(if (denied) Link.ACCESS_DENIED else Link.DEGRADED, describe(e)))
            }
            val woken = withTimeoutOrNull(backoff) { wake.receive() } != null
            backoff = if (woken) 1_000L else (backoff * 2).coerceAtMost(30_000L)
        }
    }

    private fun lost(state: LinkState) {
        _link.value = state
        // Without a connection nothing can be decided, so notifications lose their buttons.
        _attention.value.approvals.values.forEach { notifier.approval(it, actionable = false) }
    }

    private fun onHostEvent(frame: Frame) {
        val before = _attention.value
        val after = before.apply(frame.event, frame.data)
        _attention.value = after
        if (frame.event == "attention") {
            _link.value = LinkState(Link.READY)
            outboxWake.trySend(Unit)
            notifier.keepOnlyApprovals(after.approvals.keys)
            after.approvals.values.forEach { notifier.approval(it, actionable = true) }
        }
        (after.approvals.keys - before.approvals.keys).takeIf { frame.event == "approval-requested" }
            ?.forEach { notifier.approval(after.approvals.getValue(it), actionable = true) }
        (before.approvals.keys - after.approvals.keys).forEach {
            notifier.cancelApproval(it)
            _deciding.update { ids -> ids - it }
        }
        if (frame.event == "session-status") {
            val status = parseStatus(frame.data) ?: return
            if (status.state == "failed" && before.statuses[status.sessionId]?.state != "failed") notifier.failure(status)
            else if (status.state == "running") notifier.cancelFailure(status.sessionId)
        }
    }

    /** Never queued or retried: a decision is delivered now or reported as not delivered. */
    suspend fun decide(approvalId: String, decision: String) {
        val api = api ?: throw ApiException("not-connected", "Not connected.", false)
        _deciding.update { it + approvalId }
        try {
            api.decide(approvalId, decision)
        } catch (e: Exception) {
            _deciding.update { it - approvalId }
            throw e
        }
    }

    fun submit(sessionId: String, text: String, attachments: List<Attachment> = emptyList()) {
        val host = _connection.value?.hostId ?: return
        val prompt = Outgoing(UUID.randomUUID().toString(), host, sessionId, text, System.currentTimeMillis(), attachments = attachments)
        setOutbox(_outbox.value + prompt)
        outboxWake.trySend(Unit)
    }

    fun retry(requestId: String) {
        // Upload again: the desktop may have restarted and forgotten the earlier receipts.
        edit(requestId) { it.copy(state = "pending", error = null, attachments = it.attachments.map { a -> a.copy(receiptId = null) }) }
        outboxWake.trySend(Unit)
    }

    fun discard(requestId: String) {
        _outbox.value.find { it.requestId == requestId }?.let(::deleteCopies)
        setOutbox(_outbox.value.filterNot { it.requestId == requestId })
    }

    private fun deleteCopies(prompt: Outgoing) = prompt.attachments.forEach { File(it.path).delete() }

    /** Accepted prompts stay visible until their message shows up in the history. */
    fun acknowledge(requestIds: Set<String>) {
        if (_outbox.value.any { it.requestId in requestIds }) setOutbox(_outbox.value.filterNot { it.requestId in requestIds })
    }

    private fun edit(requestId: String, change: (Outgoing) -> Outgoing) =
        setOutbox(_outbox.value.map { if (it.requestId == requestId) change(it) else it })

    private fun setOutbox(items: List<Outgoing>) {
        val dayAgo = System.currentTimeMillis() - 86_400_000
        val kept = items.filterNot { it.state == "accepted" && it.createdAt < dayAgo }
        store.saveOutbox(kept)
        _outbox.value = kept
    }

    /** One sender, oldest first, so prompts arrive in the order they were written. */
    private suspend fun sendLoop() {
        while (true) {
            val api = api
            val next = _outbox.value.firstOrNull { it.state == "pending" && it.hostId == _connection.value?.hostId }
            if (api == null || next == null) {
                outboxWake.receive()
                continue
            }
            try {
                // Before uploading, while the copies are certainly here.
                withContext(Dispatchers.IO) { saveThumbnails(this@CompanionApp, next.requestId, next.attachments) }
                // Each receipt is saved as it arrives, so a retry resumes where it stopped.
                val receipts = next.attachments.mapIndexed { index, attachment ->
                    attachment.receiptId ?: api.upload(next.sessionId, attachment).also { receipt ->
                        edit(next.requestId) {
                            it.copy(attachments = it.attachments.mapIndexed { i, a -> if (i == index) a.copy(receiptId = receipt) else a })
                        }
                    }
                }
                // Discarded while uploading.
                if (_outbox.value.none { it.requestId == next.requestId }) continue
                api.prompt(next.sessionId, next.requestId, next.text, TimeZone.getDefault().id, receipts)
                edit(next.requestId) { it.copy(state = "accepted", error = null) }
                deleteCopies(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.code == "upload-expired" && next.retryCount == 0) {
                    edit(next.requestId) { it.copy(retryCount = 1, attachments = it.attachments.map { a -> a.copy(receiptId = null) }) }
                } else if (e is ApiException && !e.retryable) {
                    edit(next.requestId) { it.copy(state = "failed", error = e.message) }
                } else {
                    edit(next.requestId) { it.copy(retryCount = it.retryCount + 1, error = describe(e)) }
                    delay((1_000L shl next.retryCount.coerceAtMost(5)))
                }
            }
        }
    }
}
