/** The visible conversation, folded from Session stream frames. Pure Kotlin. */
package dev.dshcompanion

import org.json.JSONObject

data class Transcript(
    val generation: String? = null,
    val items: List<Item> = emptyList(),
    /** Ephemeral text of attempts still being written, keyed by attempt. */
    val live: Map<String, String> = emptyMap(),
    val hasMore: Boolean = false,
    val oldestSeq: Long? = null,
    val status: SessionStatus? = null,
) {
    fun apply(event: String, data: JSONObject): Transcript {
        val frame = data.text("generation")
        // A new `ready` starts a generation; anything else from an older one is late and dropped.
        if (event == "ready") return copy(generation = frame, live = emptyMap(), status = null)
        if (frame == null || frame != generation) return this
        return when (event) {
            "reset" -> parsePage(data).let { copy(items = it.items, hasMore = it.hasMore, oldestSeq = it.oldestSeq, live = emptyMap()) }
            "durable" -> data.optJSONObject("item")?.let(::parseItem)?.let(::add) ?: this
            "assistant-delta" -> data.text("attemptId")?.let {
                copy(live = live + (it to (live[it].orEmpty() + data.optString("textDelta"))))
            } ?: this
            "assistant-end" -> data.text("attemptId")?.let { copy(live = live - it) } ?: this
            "status" -> parseStatus(data)?.let { copy(status = it) } ?: this
            else -> this
        }
    }

    private fun add(item: Item): Transcript {
        val merged = (items.filterNot { it.seq == item.seq } + item).sortedBy { it.seq }
        // The durable message replaces its live text.
        return copy(items = merged, live = if (item is Item.Assistant) emptyMap() else live)
    }

    fun prepend(page: Page): Transcript {
        val known = items.mapTo(HashSet()) { it.seq }
        return copy(
            items = (page.items.filterNot { it.seq in known } + items).sortedBy { it.seq },
            hasMore = page.hasMore,
            oldestSeq = page.oldestSeq ?: oldestSeq,
        )
    }
}
