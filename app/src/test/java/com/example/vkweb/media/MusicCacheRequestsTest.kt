package com.example.vkweb.media

import com.example.vkweb.media.MusicCacheRequests.Kind
import com.example.vkweb.media.MusicCacheRequests.Outcome
import org.junit.Assert.*
import org.junit.Test

class MusicCacheRequestsTest {
    @Test
    fun acceptsEachUniqueChoiceWhileFirstJobIsStillActive() {
        val requests = MusicCacheRequests()
        val accepted = listOf("1_1", "1_2", "1_3", "1_1", "1_2").mapNotNull {
            requests.submit(it, 9, 12, Kind.SELECTION, null)
        }
        assertEquals(listOf("1_1", "1_2", "1_3"), accepted.map { it.id })
    }

    @Test
    fun manualFollowerKeepsAutomaticWorkEnabledAndReceivesActualFailure() {
        val requests = MusicCacheRequests()
        var reports = 0
        val automatic = CacheBatch(1) { reports++ }
        val manual = CacheBatch(1) { reports++ }
        val task = requests.submit("1_2", 9, 12, Kind.SELECTION, automatic)!!
        assertFalse(task.enabled(selection = false, myMusic = true))
        assertFalse(task.manualRequest)
        assertNull(requests.submit("1_2", 9, 12, Kind.MANUAL, manual))
        assertTrue(task.enabled(selection = false, myMusic = false))
        assertEquals(0, reports)
        task.finish(Outcome.FAILED, countFailure = true)
        task.finish(Outcome.ALREADY)
        assertEquals(1, automatic.failed)
        assertEquals(1, manual.failed)
        assertEquals(0, manual.already)
        assertEquals(2, reports)
    }

    @Test
    fun manualJoinAndPolicyStopCannotBothWin() {
        val requests = MusicCacheRequests()
        val manual = CacheBatch(1) {}
        val work = requests.submit("1_2", 9, 12, Kind.SELECTION, null)!!
        requests.submit("1_2", 9, 12, Kind.MANUAL, manual)
        assertFalse(work.stopIfIneligible(selection = false, myMusic = false, online = true))
        work.finish(Outcome.SAVED)
        assertEquals(1, manual.saved)

        val disabled = requests.submit("1_3", 9, 12, Kind.SELECTION, null)!!
        assertTrue(disabled.stopIfIneligible(selection = false, myMusic = false, online = true))
        val retry = requests.submit("1_3", 9, 12, Kind.MANUAL, null)!!
        assertFalse(retry.stopIfIneligible(selection = false, myMusic = false, online = true))
    }

    @Test
    fun automaticBacklogStopsAtOneFullListAndManualSaveStillJoinsOrStarts() {
        val requests = MusicCacheRequests()
        repeat(MusicPayload.MAX_TRACKS) {
            assertNotNull(requests.submit("1_$it", 9, 12, Kind.SELECTION, null))
        }
        val overflow = CacheBatch(1) {}
        assertNull(requests.submit("2_1", 9, 12, Kind.MY_MUSIC, overflow))
        assertEquals(1, overflow.failed)
        assertNotNull(requests.submit("2_1", 9, 12, Kind.MANUAL, null))
    }

    @Test
    fun lateCancelledCompletionDoesNotRemoveNewRequestForSameTrack() {
        val requests = MusicCacheRequests()
        val oldBatch = CacheBatch(1) {}
        val newBatch = CacheBatch(1) {}
        val old = requests.submit("1_2", 9, 12, Kind.SELECTION, oldBatch)!!
        val fresh = requests.submit("1_2", 9, 13, Kind.SELECTION, newBatch)!!
        old.finish(Outcome.CANCELLED)
        assertEquals(1, oldBatch.cancelled)
        assertTrue(requests.isPending("1_2", 9, 13))
        fresh.finish(Outcome.SAVED)
        assertEquals(1, newBatch.saved)
        assertFalse(requests.isPending("1_2", 9, 13))
    }

    @Test
    fun bulkIsIndependentAndUsesSharedFailureBudgetUntilManualRetry() {
        val requests = MusicCacheRequests()
        repeat(2) {
            val task = requests.submit("1_2", 9, 12, Kind.MY_MUSIC, null)!!
            assertFalse(task.manualRequest)
            assertTrue(task.enabled(selection = false, myMusic = true))
            assertTrue(task.canAttempt())
            task.finish(Outcome.FAILED, countFailure = true)
        }
        val limited = requests.submit("1_2", 9, 12, Kind.SELECTION, null)!!
        assertFalse(limited.canAttempt())
        limited.finish(Outcome.CANCELLED)
        val requested = requests.submit("1_2", 9, 12, Kind.MANUAL, null)!!
        assertTrue(requested.canAttempt())
        requested.finish(Outcome.SAVED)
        assertTrue(requests.submit("1_2", 9, 12, Kind.SELECTION, null)!!.canAttempt())
    }

    @Test
    fun bulkReportsNinetyNineExistingAndNewTasksWithNoFalseSuccess() {
        val requests = MusicCacheRequests()
        val first = requests.submit("1_1", 9, 12, Kind.SELECTION, null)!!
        var reports = 0
        val batch = CacheBatch(99) { reports++ }
        val accepted = (1..99).mapNotNull { requests.submit("1_$it", 9, 12, Kind.MANUAL, batch) }
        assertEquals(98, accepted.size)
        accepted.forEach { it.finish(Outcome.SAVED) }
        assertEquals(0, reports)
        first.finish(Outcome.FAILED, countFailure = true)
        assertEquals(1, reports)
        assertEquals(98, batch.saved)
        assertEquals(1, batch.failed)
        assertEquals(0, batch.already)
    }
}
