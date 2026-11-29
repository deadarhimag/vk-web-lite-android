package com.example.vkweb.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicListeningCacheTest {
    @Test
    fun transientFailureAllowsOneRetryAndDoesNotDuplicateRunningWork() {
        val cache = MusicListeningCache()
        assertTrue(cache.begin("1_2", enabled = true, playing = true, eligible = true))
        assertFalse(cache.begin("1_2", enabled = true, playing = true, eligible = true))
        assertTrue(cache.finish(failed = true))
        assertFalse(cache.begin("1_2", enabled = true, playing = false, eligible = true))
        assertTrue(cache.begin("1_2", enabled = true, playing = true, eligible = true))
        assertTrue(cache.finish(failed = true))
        assertFalse(cache.begin("1_2", enabled = true, playing = true, eligible = true))
    }

    @Test
    fun cancellingTheQueueDoesNotStartTheWaitingListeningEpisode() {
        val cache = MusicListeningCache()
        assertTrue(cache.begin("1_2", true, true, true))
        assertFalse(cache.begin("1_3", true, true, true))
        assertFalse(cache.finish(cancelled = true, currentCancellation = 1))
        assertFalse(cache.begin("1_3", true, true, true, cancellation = 1))
        assertTrue(cache.begin("1_4", true, true, true, cancellation = 1))
    }

    @Test
    fun playbackStartedAfterStopCanUseTheFreedSlot() {
        val cache = MusicListeningCache()
        assertTrue(cache.begin("1_2", true, true, true, cancellation = 12))
        assertFalse(cache.begin("1_3", true, true, true, cancellation = 13))
        assertTrue(cache.finish(cancelled = true, currentCancellation = 13))
        assertTrue(cache.begin("1_3", true, true, true, cancellation = 13))
    }

    @Test
    fun secondStopAlsoHoldsTheNewlyWaitingTrack() {
        val cache = MusicListeningCache()
        assertTrue(cache.begin("1_2", true, true, true, cancellation = 12))
        assertFalse(cache.begin("1_3", true, true, true, cancellation = 13))
        assertFalse(cache.finish(cancelled = true, currentCancellation = 14))
        assertFalse(cache.begin("1_3", true, true, true, cancellation = 14))
        assertTrue(cache.begin("1_4", true, true, true, cancellation = 14))
    }

    @Test
    fun onlyConfirmedEligiblePlaybackCanSubmit() {
        val cache = MusicListeningCache()
        assertFalse(cache.begin("1_2", enabled = false, playing = true, eligible = true))
        assertFalse(cache.begin("", enabled = true, playing = true, eligible = true))
        assertFalse(cache.begin("1_2", enabled = true, playing = false, eligible = true))
        assertFalse(cache.begin("1_2", enabled = true, playing = true, eligible = false))
        assertTrue(cache.begin("1_2", enabled = true, playing = true, eligible = true))
        cache.finish()
        assertFalse(cache.begin("1_2", enabled = true, playing = false, eligible = true))
        assertFalse(cache.begin("1_2", enabled = true, playing = true, eligible = true))
    }

    @Test
    fun rapidSelectionKeepsOnlyLatestEligibleTrackAndReturnCanRetry() {
        val cache = MusicListeningCache()
        assertTrue(cache.begin("1_2", true, true, true))
        assertFalse(cache.begin("1_3", true, true, true))
        assertFalse(cache.begin("1_4", true, true, true))
        cache.finish()
        assertTrue(cache.begin("1_4", true, true, true))
        cache.finish()
        assertTrue(cache.begin("1_2", true, true, true))
        cache.finish()
        assertFalse(cache.begin("1_2", false, true, true))
        assertTrue(cache.begin("1_2", true, true, true))
    }
}
