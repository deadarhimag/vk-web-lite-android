package com.example.vkweb.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class MusicCachePublicationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun writeFailureKeepsPreviousFileAndCleansPart() {
        val target = folder.newFile("track.mp3").apply { writeText("old") }
        val part = File(folder.root, "track.mp3.part")
        val result = runCatching {
            MusicCachePublication.stage(part, { true }, {
                it.write(byteArrayOf(1))
                throw IOException("write failure")
            }) { error("Failed writes must not publish") }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("old", target.readText())
        assertFalse(part.exists())
    }

    @Test
    fun cancellationDuringStagingKeepsPreviousFile() {
        val target = folder.newFile("track.mp3").apply { writeText("old") }
        val part = File(folder.root, "track.mp3.part")
        var current = true
        assertFalse(MusicCachePublication.stage(part, { current }, {
            it.write("new".toByteArray())
            current = false
        }) { error("Cancelled writes must not publish") })
        assertEquals("old", target.readText())
        assertFalse(part.exists())
    }

    @Test
    fun failedRenameKeepsExistingTargetAndCleansPart() {
        val target = folder.newFolder("destination")
        val previous = File(target, "existing").apply { writeText("old") }
        val part = File(folder.root, "track.mp3.part")
        assertFalse(MusicCachePublication.stage(part, { true }, { it.write(byteArrayOf(2)) }) {
            MusicCachePublication.rename(part, target)
        })
        assertEquals("old", previous.readText())
        assertFalse(part.exists())
    }
}
