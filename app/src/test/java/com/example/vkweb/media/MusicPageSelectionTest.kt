package com.example.vkweb.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicPageSelectionTest {
    private class Fixture {
        val timers = LinkedHashMap<Runnable, Long>()
        val expired = mutableListOf<String>()
        val selection = MusicPageSelection(
            schedule = { runnable, delay -> timers[runnable] = delay },
            unschedule = { timers.remove(it) },
            onTimeout = { expired += it },
        )
    }

    @Test
    fun onlyLatestDispatchedChoiceCompletesWaitingWithoutTrackIdentity() {
        val fixture = Fixture()
        val selection = fixture.selection
        val first = selection.select("1_2")!!
        assertNull(selection.select("1_2"))
        val oldTimer = fixture.timers.keys.single()
        val other = selection.select("1_3")!!
        val latest = selection.select("1_2")!!
        assertNotEquals(first, latest)
        oldTimer.run()
        for (token in listOf("", first, other)) {
            selection.dispatched(token)
            assertTrue(selection.waiting)
        }
        assertFalse(selection.acceptsToken(first))
        selection.dispatched(latest)
        assertFalse(selection.waiting)
        assertTrue(selection.acceptsToken(latest))
        assertTrue(fixture.timers.isEmpty())
        assertTrue(fixture.expired.isEmpty())
    }

    @Test
    fun timeExpiresWithoutAnyStateAndOldReceiptIsIgnored() {
        val fixture = Fixture()
        val selection = fixture.selection
        val token = selection.select("1_2")!!
        val timer = fixture.timers.entries.single()
        assertEquals(8_000L, timer.value)
        timer.key.run()
        timer.key.run()
        assertEquals(listOf(token), fixture.expired)
        assertFalse(selection.waiting)
        assertFalse(selection.acceptsToken(token))
        assertTrue(selection.acceptsToken(""))
        assertNotNull(selection.select("1_2"))
    }

    @Test
    fun ownershipRoutesCommandsAndNativeTakeoverCancelsPendingPageChoice() {
        val fixture = Fixture()
        val selection = fixture.selection
        val events = mutableListOf<String>()
        val page = object : PlaybackHub.Target {
            override fun onPlayerCommand(command: PlayerCommand) { events += "page_$command" }
            override fun onPlaybackTakenOver() { selection.clear(); events += "native_owns" }
            override fun onPlaybackReleased() { events += "page_released" }
        }
        val native = object : PlaybackHub.Target {
            override fun onPlayerCommand(command: PlayerCommand) { events += "native_$command" }
        }
        PlaybackHub.attach(page)
        try {
            val abandoned = selection.select("1_2")!!
            val abandonedTimer = fixture.timers.keys.single()
            PlaybackHub.takeOver(native)
            assertFalse(selection.acceptsToken(abandoned))
            abandonedTimer.run()
            assertTrue(fixture.expired.isEmpty())
            assertNotNull(selection.select("1_2"))
            PlaybackHub.send(PlayerCommand.NEXT)
            PlaybackHub.release(page)
            PlaybackHub.send(PlayerCommand.PLAY)
            PlaybackHub.release(native)
            PlaybackHub.release(native)
            PlaybackHub.send(PlayerCommand.PAUSE)
            assertEquals(listOf("native_owns", "native_NEXT", "native_PLAY", "page_released", "page_PAUSE"), events)
        } finally {
            PlaybackHub.release(native)
            PlaybackHub.detach(page)
        }
    }
}
