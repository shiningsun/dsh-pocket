/** App-private settings and the prompt outbox. There is no secret to protect. */
package dev.dshcompanion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Connection(val url: String, val hostId: String, val login: String)

data class Outgoing(
    val requestId: String,
    val hostId: String,
    val sessionId: String,
    val text: String,
    val createdAt: Long,
    /** pending, accepted or failed */
    val state: String = "pending",
    val retryCount: Int = 0,
    val error: String? = null,
    val attachments: List<Attachment> = emptyList(),
)

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("companion", Context.MODE_PRIVATE)

    var connection: Connection?
        get() {
            val url = prefs.getString("url", null) ?: return null
            return Connection(url, prefs.getString("hostId", "")!!, prefs.getString("login", "")!!)
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) remove("url").remove("hostId").remove("login")
                else putString("url", value.url).putString("hostId", value.hostId).putString("login", value.login)
            }.commit()
        }

    /** Every computer this phone has connected to; [connection] is the one in use. */
    var computers: List<Connection>
        get() {
            // Versions before there was a list stored only the one in use.
            val array = JSONArray(prefs.getString("computers", null) ?: return listOfNotNull(connection))
            return (0 until array.length()).map { array.getJSONObject(it) }
                .map { Connection(it.getString("url"), it.getString("hostId"), it.getString("login")) }
        }
        set(value) {
            val array = JSONArray(value.map { JSONObject().put("url", it.url).put("hostId", it.hostId).put("login", it.login) })
            prefs.edit().putString("computers", array.toString()).commit()
        }

    fun loadOutbox(): List<Outgoing> {
        val array = JSONArray(prefs.getString("outbox", "[]"))
        return (0 until array.length()).map { array.getJSONObject(it) }.map {
            Outgoing(
                requestId = it.getString("requestId"),
                hostId = it.getString("hostId"),
                sessionId = it.getString("sessionId"),
                text = it.getString("text"),
                createdAt = it.getLong("createdAt"),
                state = it.getString("state"),
                retryCount = it.getInt("retryCount"),
                error = it.text("error"),
                attachments = it.optJSONArray("attachments")?.let { list ->
                    (0 until list.length()).map { index -> Attachment.from(list.getJSONObject(index)) }
                }.orEmpty(),
            )
        }
    }

    /** Committed synchronously: a prompt must be on disk before its first send. */
    fun saveOutbox(items: List<Outgoing>) {
        val array = JSONArray(items.map {
            JSONObject()
                .put("requestId", it.requestId).put("hostId", it.hostId).put("sessionId", it.sessionId)
                .put("text", it.text).put("mode", "queue").put("createdAt", it.createdAt)
                .put("state", it.state).put("retryCount", it.retryCount).put("error", it.error)
                .put("attachments", JSONArray(it.attachments.map(Attachment::toJson)))
        })
        prefs.edit().putString("outbox", array.toString()).commit()
    }
}
