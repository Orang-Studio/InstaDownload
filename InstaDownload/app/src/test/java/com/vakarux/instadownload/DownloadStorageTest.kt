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

    @Test
    fun savedDatesAlwaysIncrease() {
        val now = 5_000_000_000L
        assertEquals(listOf(now, now + 1, now + 2, now + 10), listOf(now, now, now + 1, now + 10).map(::nextSavedAtSec))
    }

    private fun box(type: String, body: ByteArray): ByteArray =
        java.nio.ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()

    private fun stamp(content: ByteArray): Pair<Boolean, ByteArray> {
        val file = java.io.File.createTempFile("stamp", ".mp4")
        try {
            file.writeBytes(content)
            val stamped = java.io.RandomAccessFile(file, "rw").use { setMp4CreationTime(it.channel, it.channel, 1000) }
            return stamped to file.readBytes()
        } finally {
            file.delete()
        }
    }

    @Test
    fun mp4CreationTimeChangesOnlyTheDate() {
        val time = 1000 + 2_082_844_800L
        for (version in 0..1) {
            val mvhd = ByteArray(100).also { it[0] = version.toByte() }
            val expected = java.nio.ByteBuffer.wrap(mvhd.copyOf()).apply {
                if (version == 1) putLong(4, time) else putInt(4, time.toInt())
            }.array()
            val before = box("ftyp", ByteArray(4)) + box("mdat", ByteArray(50))
            val (stamped, result) = stamp(before + box("moov", box("mvhd", mvhd)))
            assertEquals(true, stamped)
            org.junit.Assert.assertArrayEquals(before + box("moov", box("mvhd", expected)), result)
        }
    }

    @Test
    fun brokenMp4IsLeftAlone() {
        val content = box("ftyp", ByteArray(4)) + byteArrayOf(0, 0, 0, 2, 1, 1, 1, 1, 1)
        val (stamped, result) = stamp(content)
        assertFalse(stamped)
        org.junit.Assert.assertArrayEquals(content, result)
    }
}
