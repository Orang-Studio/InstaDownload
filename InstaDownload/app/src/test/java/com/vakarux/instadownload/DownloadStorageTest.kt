package com.vakarux.instadownload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class DownloadStorageTest {
    @Test
    fun takeSafeKeepsWholeEmoji() {
        assertEquals("a\uD83D\uDE00", "a\uD83D\uDE00b".takeSafe(2))
    }

    @Test
    fun takeSafeDropsLoneSurrogates() {
        assertEquals("ab", "a\uD83Db".takeSafe())
    }

    @Test
    fun cleanupRunsAndKeepsOriginalError() {
        val error = IOException("network")
        var cleaned = false
        val thrown = assertThrows(IOException::class.java) {
            cleanupOnFailure<Unit>({ cleaned = true; error("cleanup") }) { throw error }
        }
        assertSame(error, thrown)
        assertEquals(true, cleaned)
    }

    @Test
    fun freeFileNeverReusesAName() {
        val dir = java.nio.file.Files.createTempDirectory("free").toFile()
        try {
            assertEquals("a.jpg", freeFile(dir, "a.jpg").name)
            java.io.File(dir, "a.jpg").createNewFile()
            assertEquals("a (1).jpg", freeFile(dir, "a.jpg").name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cleanupSkippedOnSuccess() {
        var cleaned = false
        assertEquals(1, cleanupOnFailure({ cleaned = true }) { 1 })
        assertFalse(cleaned)
    }
}
