package com.example.vkweb.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MusicDownloadTest {
    @Test fun selectedIdDoesNotConfirmPlaybackOrAnUnrelatedSource() {
        val payload = JSONObject().put("type", "state").put("playing", true)
            .put("trackId", "2_1").put("selectedMusicId", "2_2")
            .put("selectionRoute", "/audio".hashCode())
            .put("audioTrackId", "2_2").put("audioUrl", "https://cs1.vkuseraudio.ru/fixture.mp3")
            .put("audioExpiresAt", 2000)
        val state = MediaState.fromJson(payload.toString(), now = 1000)!!
        assertEquals("2_2", state.selectedMusicId)
        assertEquals("/audio".hashCode(), state.selectionRoute)
        assertEquals("", state.playingTrackId)
        assertEquals("", state.audioUrl)
        payload.put("playing", false)
        assertEquals("", MediaState.fromJson(payload.toString())?.selectedMusicId)
        payload.put("playing", true).put("selectedMusicId", "invalid")
        assertEquals("", MediaState.fromJson(payload.toString())?.selectedMusicId)
    }


    @Test
    fun prefersLargeCoverAndKeepsTags() {
        val d = MusicDownload.fromJson(JSONObject(
            """{"id":"-1_2","sourceId":"-1_2","url":"https://cs1.vkuseraudio.ru/a/b.mp3","expiresAt":2000,"observedAt":950,"title":"T","artist":"A","album":"Al",
               "cover":"https://sun9-1.userapi.com/s.jpg","coverLarge":"https://sun9-1.userapi.com/l.jpg"}""",
        ), now = 1000)!!
        assertEquals(2000L, d.streamExpiresAt)
        assertEquals(950L, d.streamObservedAt)
        assertEquals("https://sun9-1.userapi.com/l.jpg", d.coverUrl)
        assertEquals("Al", d.album)
    }

    @Test
    fun busyRefusalIsKept() {
        val d = MusicDownload.fromJson(JSONObject("""{"id":"1_2","url":"","ok":false,"reason":"busy"}"""))!!
        assertFalse(d.ok)
        assertEquals(MusicDownload.REASON_BUSY, d.reason)
    }

    @Test
    fun foreignStreamRejected() {
        assertNull(MusicDownload.fromJson(JSONObject("""{"id":"1_2","sourceId":"1_2","expiresAt":2000,"url":"https://evil.example/a.mp3"}"""), now = 1000))
        assertNull(MusicDownload.fromJson(JSONObject("""{"id":"x","sourceId":"x","expiresAt":2000,"url":"https://cs1.vkuseraudio.ru/a.mp3"}"""), now = 1000))
    }

    @Test
    fun sourceForAnotherTrackOrWithoutIdentityIsRejected() {
        assertNull(MusicDownload.fromJson(JSONObject(
            """{"id":"1_2","sourceId":"1_1","expiresAt":2000,"url":"https://cs1.vkuseraudio.ru/a.mp3"}""",
        ), now = 1000))
        val message = """{"type":"state","trackId":"1_2","audioExpiresAt":2000,"audioUrl":"https://cs1.vkuseraudio.ru/a.mp3"}"""
        assertEquals("", MediaState.fromJson(message, now = 1000)?.audioUrl)
        val payload = JSONObject(message).put("audioTrackId", "1_1")
        assertEquals("", MediaState.fromJson(payload.toString(), now = 1000)?.audioUrl)
        payload.put("audioTrackId", "1_2").put("audioExpiresAt", 2000).put("audioObservedAt", 950)
        val state = MediaState.fromJson(payload.toString(), now = 1000)!!
        assertEquals("https://cs1.vkuseraudio.ru/a.mp3", state.audioUrl)
        assertEquals(2000L, state.audioExpiresAt)
        assertEquals(950L, state.audioObservedAt)
        assertEquals("", MediaState.fromJson(payload.toString(), now = 2000)?.audioUrl)
    }

    @Test
    fun hlsStreamAccepted() {
        val d = MusicDownload.fromJson(JSONObject("""{"id":"1_2","sourceId":"1_2","url":"https://vd12.okcdn.ru/expires/1/a/video.m3u8","expiresAt":2000}"""), now = 1000)
        assertEquals("https://vd12.okcdn.ru/expires/1/a/video.m3u8", d?.url)
    }

    @Test
    fun downloadDoesNotCreateALifetimeForAnUnrelatedOrExpiredUrl() {
        val raw = JSONObject("""{"id":"1_2","sourceId":"1_2","url":"https://cs1.vkuseraudio.ru/a.mp3","expiresAt":1000}""")
        assertNull(MusicDownload.fromJson(raw, now = 1000))
        raw.remove("expiresAt")
        assertNull(MusicDownload.fromJson(raw, now = 1000))
        val track = MusicTrack("1_2", "T", "A", 1, "", streamUrl = "mp3", streamExpiresAt = 9000)
        assertEquals(0L, MusicDownload.of(track, "dash").streamExpiresAt)
        assertEquals(1700L, MusicDownload.of(track, "dash", expiresAt = 1700).streamExpiresAt)
    }

    @Test
    fun cacheFileNameCarriesIdAndIsSafe() {
        val name = MusicCache.displayName("-12_34", "AC/DC", "Back: In (Black)?")
        assertEquals("AC_DC - Back_ In _Black__ (-12_34).mp3", name)
        assertEquals("-12_34", MusicCache.idFromName(name))
        assertEquals("VK track (1_2).mp3", MusicCache.displayName("1_2", "", " "))
        // Имена кэша 4.90–4.96 в папке приложения.
        assertEquals("5_6", MusicCache.idFromName("5_6.mp3"))
        assertNull(MusicCache.idFromName("Чужая песня.mp3"))
        assertNull(MusicCache.idFromName("x (1_2).mp3.part"))
        // MediaStore добавил суффикс (1) после номера при совпадении имён.
        assertEquals("1_2", MusicCache.idFromName("A - B (1_2) (1).mp3"))
    }
}
