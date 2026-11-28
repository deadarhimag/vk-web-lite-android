package com.example.vkweb.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicPageSelectionTest {
    @Test
    fun onlyLatestConfirmedChoiceCanTakeOwnership() {
        val selection = MusicPageSelection()
        assertTrue(selection.select("1_2", 1000))
        assertFalse(selection.select("1_2", 1100))
        assertFalse(selection.accept("", 1200))
        assertTrue(selection.select("1_3", 1300))
        assertFalse(selection.accept("1_2", 1500))
        assertTrue(selection.accept("1_3", 1600))
        assertTrue(selection.accept("", 1800))
    }

    @Test
    fun ownershipRoutesCommandsAndNativeTakeoverCancelsPendingPageChoice() {
        val selection = MusicPageSelection()
        val events = mutableListOf<String>()
        val page = object : PlaybackHub.Target {
            override fun onPlayerCommand(command: PlayerCommand) { events += "page_$command" }
            override fun onPlaybackTakenOver() { selection.clear(); events += "native_owns" }
        }
        val native = object : PlaybackHub.Target {
            override fun onPlayerCommand(command: PlayerCommand) { events += "native_$command" }
        }
        PlaybackHub.attach(page)
        try {
            assertTrue(selection.select("1_2", 1000))
            PlaybackHub.takeOver(native)
            assertTrue(selection.select("1_2", 1200))
            PlaybackHub.send(PlayerCommand.NEXT)
            PlaybackHub.release(native)
            PlaybackHub.send(PlayerCommand.PAUSE)
            assertEquals(listOf("native_owns", "native_NEXT", "page_PAUSE"), events)
        } finally {
            PlaybackHub.release(native)
            PlaybackHub.detach(page)
        }
    }
}
