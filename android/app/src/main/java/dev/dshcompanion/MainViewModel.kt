package dev.dshcompanion

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class Sessions(val items: List<Session> = emptyList(), val workspaces: List<Workspace> = emptyList(), val loading: Boolean = false, val error: String? = null)

/** What the open Session runs with, and what it could run with. */
data class Settings(
    val sessionId: String,
    val current: SessionSettings,
    val models: List<Model>,
    val permissions: List<Permission>,
    val saving: Boolean = false,
)

data class Conversation(
    val sessionId: String,
    val transcript: Transcript = Transcript(),
    val connected: Boolean = false,
    val error: String? = null,
    val loadingOlder: Boolean = false,
)

class MainViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    val app = application as CompanionApp

    private val _selected = MutableStateFlow(saved.get<String>(EXTRA_SESSION))
    val selected = _selected.asStateFlow()
    private val _sessions = MutableStateFlow(Sessions())
    val sessions = _sessions.asStateFlow()
    private val _conversation = MutableStateFlow<Conversation?>(null)
    val conversation = _conversation.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice = _notice.asStateFlow()
    private val _connecting = MutableStateFlow(false)
    val connecting = _connecting.asStateFlow()

    /** The address screen is showing, to add another computer. */
    val adding = saved.getStateFlow("adding", false)

    fun addComputer(show: Boolean) {
        say(null)
        saved["adding"] = show
    }

    fun switchTo(computer: Connection) {
        if (computer == app.connection.value) return
        forget()
        app.switchTo(computer)
    }

    /** Drops everything shown from the computer being left. */
    private fun forget() {
        open(null)
        say(null)
        _settings.value = null
        createIds.clear()
        _sessions.value = Sessions()
        _conversation.value = null
    }

    private val _creating = MutableStateFlow(false)
    val creating = _creating.asStateFlow()
    /** Kept until a creation succeeds, so trying again reuses it. */
    private val createIds = HashMap<String?, String>()

    fun create(workspaceId: String?) {
        val api = app.api ?: return
        if (_creating.value) return
        _creating.value = true
        viewModelScope.launch {
            try {
                val sessionId = api.createSession(createIds.getOrPut(workspaceId) { UUID.randomUUID().toString() }, workspaceId)
                if (app.api !== api) return@launch
                createIds.remove(workspaceId)
                say(null)
                open(sessionId)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not start a session. ${describe(e)}")
            } finally {
                _creating.value = false
            }
        }
    }

    private val _settings = MutableStateFlow<Settings?>(null)
    val settings = _settings.asStateFlow()

    suspend fun loadSettings(sessionId: String) {
        val api = app.api ?: return
        try {
            val loaded = Settings(sessionId, api.settings(sessionId), api.models(), api.permissions())
            if (app.api === api) _settings.value = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("Model and permissions unavailable. ${describe(e)}")
        }
    }

    fun setModel(sessionId: String, choice: ModelChoice) = change(sessionId) { it.selectModel(sessionId, choice) }

    fun setPermission(sessionId: String, preset: String) = change(sessionId) { it.setPermission(sessionId, preset) }

    /** Shows what the desktop reports afterwards, never what was merely requested. */
    private fun change(sessionId: String, request: suspend (Api) -> Unit) {
        val api = app.api ?: return
        if (_settings.value?.saving == true) return
        _settings.update { it?.copy(saving = true) }
        viewModelScope.launch {
            try {
                request(api)
                say(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Not changed. ${describe(e)}")
            }
            _settings.update { it?.copy(saving = false) }
            if (_selected.value == sessionId) loadSettings(sessionId)
        }
    }

    fun open(sessionId: String?) {
        saved[EXTRA_SESSION] = sessionId
        _selected.value = sessionId
        if (sessionId != null && _conversation.value?.sessionId != sessionId) _conversation.value = Conversation(sessionId)
    }

    fun say(message: String?) {
        _notice.value = message
    }

    fun connect(input: String) {
        val url = normalizeBaseUrl(input, BuildConfig.DEBUG)
            ?: return say("Enter your desktop's address, like https://name.tailnet.ts.net:8443")
        if (_connecting.value) return
        _connecting.value = true
        viewModelScope.launch {
            try {
                val before = app.api
                app.connect(url)
                if (app.api !== before) forget() else say(null)
                saved["adding"] = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(describe(e))
            } finally {
                _connecting.value = false
            }
        }
    }

    fun disconnect() {
        forget()
        app.disconnect()
    }

    fun refresh() {
        val api = app.api ?: return
        _sessions.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val loaded = Sessions(api.sessions().sortedByDescending { it.updatedAt }, api.workspaces())
                if (app.api === api) _sessions.value = loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (app.api === api) _sessions.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    /** Runs while the conversation is on screen; reconnects until cancelled. */
    suspend fun follow(sessionId: String) {
        if (_conversation.value?.sessionId != sessionId) _conversation.value = Conversation(sessionId)
        var backoff = 1_000L
        while (true) {
            val api = app.api ?: return
            var retry = true
            try {
                api.follow(sessionId).collect { frame ->
                    if (frame.event == "stream-error") {
                        retry = frame.data.optBoolean("retryable")
                        throw ApiException(frame.data.optString("code"), frame.data.optString("message"), retry)
                    }
                    backoff = 1_000L
                    update(sessionId) {
                        val transcript = it.transcript.apply(frame.event, frame.data)
                        it.copy(transcript = transcript, connected = true, error = null)
                    }
                    app.acknowledge(_conversation.value!!.transcript.items.mapNotNullTo(HashSet()) { (it as? Item.User)?.requestId })
                }
            } catch (e: CancellationException) {
                update(sessionId) { it.copy(connected = false) }
                throw e
            } catch (e: Exception) {
                if (e is ApiException && !e.retryable) retry = false
                update(sessionId) { it.copy(connected = false, error = describe(e)) }
            }
            if (!retry) return
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(15_000L)
        }
    }

    fun loadOlder() {
        val api = app.api ?: return
        val current = _conversation.value ?: return
        val before = current.transcript.oldestSeq ?: return
        if (current.loadingOlder) return
        update(current.sessionId) { it.copy(loadingOlder = true) }
        viewModelScope.launch {
            try {
                val page = api.history(current.sessionId, before)
                update(current.sessionId) { it.copy(transcript = it.transcript.prepend(page), loadingOlder = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(current.sessionId) { it.copy(loadingOlder = false) }
                say(describe(e))
            }
        }
    }

    fun decide(approvalId: String, decision: String) {
        viewModelScope.launch {
            try {
                app.decide(approvalId, decision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Decision not delivered. ${describe(e)}")
            }
        }
    }

    private fun update(sessionId: String, change: (Conversation) -> Conversation) {
        _conversation.update { if (it?.sessionId == sessionId) change(it) else it }
    }
}
