package dev.dshcompanion

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProtocolTest {
    private fun json(text: String) = JSONObject(text)

    @Test fun onlyTailnetHttpsAddressesAreAccepted() {
        assertEquals("https://pc.tail1.ts.net:8443", normalizeBaseUrl(" pc.tail1.ts.net:8443/ ", false))
        assertNull(normalizeBaseUrl("http://pc.tail1.ts.net", false))
        assertNull(normalizeBaseUrl("https://example.com", false))
        assertNull(normalizeBaseUrl("https://pc.ts.net.example.com", false))
        assertNull(normalizeBaseUrl("https://user@pc.ts.net", false))
        assertNull(normalizeBaseUrl("https://pc.ts.net/?q=1", false))
        assertNull(normalizeBaseUrl("http://127.0.0.1:41900", false))
        assertEquals("http://127.0.0.1:41900", normalizeBaseUrl("http://127.0.0.1:41900", true))
        assertEquals("http://100.64.1.2:8443", normalizeBaseUrl("100.64.1.2", false))
        assertEquals("http://100.101.102.103:9000", normalizeBaseUrl("https://100.101.102.103:9000/", false))
        assertNull(normalizeBaseUrl("100.128.0.1", false))
        assertNull(normalizeBaseUrl("192.168.1.5:8443", false))
    }

    @Test fun nullAndUnknownFieldsAreTolerated() {
        val session = parseSessions(json("""{"items":[{"sessionId":"s","title":null,"future":1}]}""")).single()
        assertNull(session.title)
        assertNull(parseItem(json("""{"kind":"something-new","seq":3}""")))
    }

    @Test fun transcriptFoldsFramesAndDropsOldGenerations() {
        fun Transcript.on(event: String, data: String) = apply(event, json(data))
        var t = Transcript()
            .on("ready", """{"generation":"a"}""")
            .on("reset", """{"generation":"a","items":[{"kind":"user-message","seq":1,"text":"hi"}],"hasMore":true,"oldestSeq":1}""")
            .on("assistant-delta", """{"generation":"a","attemptId":"x","textDelta":"hel"}""")
            .on("assistant-delta", """{"generation":"a","attemptId":"x","textDelta":"lo"}""")
        assertEquals("hello", t.live["x"])
        t = t.on("durable", """{"generation":"a","item":{"kind":"assistant-message","seq":2,"text":"hello"}}""")
            .on("durable", """{"generation":"a","item":{"kind":"assistant-message","seq":2,"text":"hello"}}""")
        assertEquals(2, t.items.size)
        assertEquals(emptyMap<String, String>(), t.live)

        t = t.on("ready", """{"generation":"b"}""").on("durable", """{"generation":"a","item":{"kind":"user-message","seq":9,"text":"late"}}""")
        assertEquals(2, t.items.size)
    }

    @Test fun attentionSnapshotReplacesWhatWasHeld() {
        val held = Attention().apply("approval-requested", json("""{"approvalId":"1","sessionId":"s","toolName":"bash"}"""))
        assertEquals(1, held.approvals.size)
        assertEquals(0, held.apply("attention", json("""{"approvals":[],"sessions":[]}""")).approvals.size)
        assertEquals(0, held.apply("approval-resolved", json("""{"approvalId":"1"}""")).approvals.size)
    }

    @Test fun recordingsUseTheCanonicalWaveHeader() {
        val bytes = java.nio.ByteBuffer.wrap(wave(ByteArray(6))).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(50, bytes.capacity())
        assertEquals(42, bytes.getInt(4))
        assertEquals(16_000, bytes.getInt(24))
        assertEquals(32_000, bytes.getInt(28))
        assertEquals(6, bytes.getInt(40))
    }

    @Test fun sessionsAreGroupedByWorkspaceAndArchivedOnesKeptApart() {
        fun session(id: String, archived: Boolean = false) = Session(id, id, null, null, false, archived)
        val sessions = listOf(session("a"), session("b", archived = true), session("c"))
        val workspaces = listOf(Workspace("one", "One", "/one", setOf("a", "b")), Workspace("empty", "Empty", "/empty"))
        val live = groupSessions(sessions, workspaces, archived = false)
        assertEquals(listOf("one", "empty", null), live.map { it.workspaceId })
        assertEquals(listOf(listOf("a"), emptyList<String>(), listOf("c")), live.map { group -> group.sessions.map { it.id } })
        assertEquals(listOf("one"), groupSessions(sessions, workspaces, archived = true).map { it.workspaceId })
    }

    @Test fun aComputerIsNamedByItsTailscaleName() {
        assertEquals("desktop", tailnetName("desktop.example.ts.net"))
        assertEquals("desktop", tailnetName("desktop.example.ts.net."))
        assertEquals(null, tailnetName("100.101.102.103"))
    }

    @Test fun computersAreListedOnce() {
        val first = Connection("https://first.example.ts.net:8443", "one", "me")
        val second = Connection("https://second.example.ts.net:8443", "two", "me")
        val both = listOf(first).including(second)
        assertEquals(listOf(first, second), both)
        // The same computer at a new address, and a new install at a known address, replace their entries in place.
        val moved = first.copy(url = "http://100.101.102.103:8443")
        assertEquals(listOf(moved, second), both.including(moved))
        val reinstalled = first.copy(hostId = "three")
        assertEquals(listOf(reinstalled, second), both.including(reinstalled))
    }
}
