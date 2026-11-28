package com.example.vkweb.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class MusicCacheRequestsTest {
    @Test
    fun lateCancelledCompletionDoesNotRemoveNewRequestForSameTrack() {
        val requests = MusicCacheRequests()
        val oldBatch = CacheBatch(1) {}
        val newBatch = CacheBatch(1) {}
        val old = requests.start("1_2", 9, 12, oldBatch)
        assertSame(old, requests.current("1_2", 9, 12))
        assertNull(requests.current("1_2", 9, 13))
        val fresh = requests.start("1_2", 9, 13, newBatch)
        assertEquals(listOf(oldBatch), requests.finish("1_2", old))
        assertSame(fresh, requests.current("1_2", 9, 13))
        assertEquals(listOf(newBatch), requests.finish("1_2", fresh))
        assertNull(requests.current("1_2", 9, 13))
    }
}
