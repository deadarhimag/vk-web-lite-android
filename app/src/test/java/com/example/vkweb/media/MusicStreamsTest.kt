package com.example.vkweb.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicStreamsTest {

    @Test
    fun foreignAndMissingStreamsAreMissing() {
        val s = MusicStreams.fromJson(JSONObject(
            """{"items":[{"id":"1_1","sourceId":"1_1","expiresAt":5000,"observedAt":900,"url":"https://cs1.vkuseraudio.ru/a.mp3"},{"id":"1_2","sourceId":"1_2","expiresAt":5000,"url":"https://evil.example/b.mp3"},
               {"id":"bad","sourceId":"bad","expiresAt":5000,"url":"https://cs1.vkuseraudio.ru/c.mp3"}],"missing":["1_3","1_3","x"]}""",
        ), now = 1000)
        assertEquals(mapOf("1_1" to MusicStreamSource("https://cs1.vkuseraudio.ru/a.mp3", 5000, 900)), s.sources)
        assertEquals(listOf("1_2", "1_3"), s.missing)
        assertEquals(false, s.byPlay)
    }

    @Test
    fun unknownOrDifferentSourceIdentityCannotReachCacheWorker() {
        val result = MusicStreams.fromJson(JSONObject(
            """{"byPlay":true,"operation":"job","items":[
                {"id":"1_1","sourceId":"1_2","expiresAt":5000,"url":"https://cs1.vkuseraudio.ru/a.mp3"},
                {"id":"1_2","expiresAt":5000,"url":"https://cs1.vkuseraudio.ru/b.mp3"}]}""",
        ), now = 1000)
        assertEquals(emptyMap<String, MusicStreamSource>(), result.sources)
        assertEquals(listOf("1_1", "1_2"), result.missing)
        assertEquals("job", result.operation)
    }

    @Test
    fun exactDeadlineIsNotRenewedByRepeatedBridgeDelivery() {
        val item = JSONObject("""{"id":"1_1","sourceId":"1_1","url":"https://cs1.vkuseraudio.ru/a.mp3","expiresAt":2000,"observedAt":700}""")
        val message = JSONObject().put("items", org.json.JSONArray().put(item))
        val received = MusicStreams.fromJson(message, now = 1999)
        assertEquals(2000L, received.sources.getValue("1_1").expiresAt)
        assertEquals(700L, received.sources.getValue("1_1").observedAt)
        assertEquals(listOf("1_1"), MusicStreams.fromJson(message, now = 2000).missing)
        item.remove("expiresAt")
        assertEquals(listOf("1_1"), MusicStreams.fromJson(message, now = 1000).missing)
    }

    @Test
    fun playerAnswerIsMarked() {
        val s = MusicStreams.fromJson(JSONObject("""{"byPlay":true,"items":[],"missing":["5_6"]}"""))
        assertEquals(true, s.byPlay)
        assertEquals(listOf("5_6"), s.missing)
    }
}
