/** HTTPS and SSE access to the companion. No credential is sent: Tailscale identifies the phone. */
package dev.dshcompanion

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONObject

class ApiException(val code: String, message: String, val retryable: Boolean, val status: Int = 0) : IOException(message)

data class Frame(val event: String, val data: JSONObject)

private fun errorOf(status: Int, body: String?): ApiException {
    val error = runCatching { JSONObject(body!!).getJSONObject("error") }.getOrNull()
        ?: return ApiException("http-$status", "The desktop answered with HTTP $status.", status >= 500, status)
    val code = error.optString("code")
    val message = when (code) {
        "identity-missing" -> "No Tailscale identity. Is this phone signed in to Tailscale (not tagged)?"
        "account-not-allowed" -> "This Tailscale account is not allowed by the desktop."
        else -> error.optString("message")
    }
    return ApiException(code, message, error.optBoolean("retryable"), status)
}

fun describe(error: Throwable): String = when (error) {
    is ApiException -> error.message!!
    is IOException -> "Can't reach the desktop. Check that Tailscale is on and DSH is running."
    else -> error.message ?: "Something went wrong."
}

class Api(val baseUrl: String, private val tunnelUp: () -> Boolean = { true }) {
    private val client = OkHttpClient.Builder()
        // Plain HTTP is private only inside the tunnel, so nothing is sent to an IP without it.
        .addInterceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps && isTailscaleIp(url.host) && !tunnelUp()) throw IOException("Turn on Tailscale to reach the desktop.")
            chain.proceed(chain.request())
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    // Heartbeats arrive every 15 s, so silence this long means the connection is gone.
    private val streaming = client.newBuilder().readTimeout(45, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()

    // No overall limit for a large file; only a stalled connection ends it.
    private val uploading = client.newBuilder().callTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()

    private suspend fun call(path: String, body: JSONObject? = null): JSONObject {
        val request = Request.Builder().url(baseUrl + path)
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        return execute(client, request)
    }

    private suspend fun execute(client: OkHttpClient, request: Request.Builder): JSONObject = suspendCancellableCoroutine { done ->
        val call = client.newCall(request.build())
        done.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = done.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val text = it.body.string()
                        if (!it.isSuccessful) throw errorOf(it.code, text)
                        JSONObject(text)
                    }
                }
                result.fold(done::resume) { done.resumeWithException(it as? IOException ?: IOException("The desktop sent an unreadable answer.")) }
            }
        })
    }

    suspend fun me(): JSONObject = call("/v1/me")

    suspend fun sessions(): List<Session> = parseSessions(call("/v1/sessions"))

    suspend fun workspaces(): List<Workspace> = parseWorkspaces(call("/v1/workspaces"))

    /** Repeating a request ID returns the same Session, so a retry cannot create two. */
    suspend fun createSession(requestId: String, workspaceId: String?): String =
        call("/v1/sessions", JSONObject().put("requestId", requestId).put("workspaceId", workspaceId)).getString("sessionId")

    suspend fun speech(): Speech = call("/v1/speech").let {
        Speech(it.optBoolean("available"), it.optBoolean("waking"), it.optInt("maxSeconds", 120))
    }

    /** Empty when no speech was recognized. Waking the recognizer can take a while. */
    suspend fun transcribe(wave: ByteArray): String {
        val request = Request.Builder().url("$baseUrl/v1/transcriptions").post(wave.toRequestBody("audio/wav".toMediaType()))
        return execute(uploading, request).optString("text")
    }

    suspend fun models(): List<Model> = parseModels(call("/v1/models"))

    suspend fun permissions(): List<Permission> = parsePermissions(call("/v1/permissions"))

    suspend fun settings(sessionId: String): SessionSettings = parseSettings(call("/v1/sessions/${encode(sessionId)}/settings"))

    suspend fun selectModel(sessionId: String, choice: ModelChoice) {
        val body = JSONObject().put("provider", choice.provider).put("model", choice.model).put("reasoningEffort", choice.effort)
        call("/v1/sessions/${encode(sessionId)}/model", body)
    }

    suspend fun setPermission(sessionId: String, preset: String) {
        call("/v1/sessions/${encode(sessionId)}/permission", JSONObject().put("preset", preset))
    }

    suspend fun history(sessionId: String, beforeSeq: Long): Page =
        parsePage(call("/v1/sessions/${encode(sessionId)}/history?beforeSeq=$beforeSeq"))

    suspend fun upload(sessionId: String, attachment: Attachment): String {
        val type = attachment.mime.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        val kind = if (attachment.asImage) "image" else "file"
        val name = java.net.URLEncoder.encode(attachment.name, "UTF-8").replace("+", "%20")
        val request = Request.Builder().url("$baseUrl/v1/sessions/${encode(sessionId)}/uploads?kind=$kind&name=$name")
            .post(java.io.File(attachment.path).asRequestBody(type))
        return execute(uploading, request).getString("receiptId")
    }

    suspend fun prompt(sessionId: String, requestId: String, text: String, timeZone: String, attachments: List<String> = emptyList()) {
        val body = JSONObject().put("requestId", requestId).put("text", text).put("mode", "queue").put("clientTimeZone", timeZone)
        if (attachments.isNotEmpty()) body.put("attachments", org.json.JSONArray(attachments))
        call("/v1/sessions/${encode(sessionId)}/prompts", body)
    }

    suspend fun decide(approvalId: String, decision: String) {
        call("/v1/approvals/$approvalId/decision", JSONObject().put("decision", decision))
    }

    fun events(): Flow<Frame> = stream("/v1/events")

    fun follow(sessionId: String): Flow<Frame> = stream("/v1/sessions/${encode(sessionId)}/stream")

    /** Completes or fails when the connection ends; the caller decides whether to reconnect. */
    private fun stream(path: String): Flow<Frame> = callbackFlow {
        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val json = runCatching { JSONObject(data) }.getOrNull() ?: return
                trySend(Frame(type ?: "message", json))
            }

            override fun onClosed(eventSource: EventSource) {
                close(IOException("The stream ended."))
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val refused = response?.takeIf { !it.isSuccessful }
                close(refused?.let { errorOf(it.code, runCatching { it.peekBody(65_536).string() }.getOrNull()) } ?: IOException(t))
            }
        }
        val request = Request.Builder().url(baseUrl + path).header("Accept", "text/event-stream").build()
        val source = EventSources.createFactory(streaming).newEventSource(request, listener)
        awaitClose { source.cancel() }
    }.buffer(Channel.UNLIMITED)

    private fun encode(sessionId: String) = java.net.URLEncoder.encode(sessionId, "UTF-8")
}
