package com.vakarux.instadownload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramDownloaderTest {
    @Test
    fun extractsProfileUsername() {
        assertEquals("some.user_1", InstagramDownloader.extractProfileUsername("https://www.instagram.com/some.user_1/?hl=en"))
    }

    @Test
    fun postLinksAreNotProfiles() {
        assertNull(InstagramDownloader.extractProfileUsername("https://www.instagram.com/p/ABC123/"))
        assertNull(InstagramDownloader.extractProfileUsername("https://www.instagram.com/explore/"))
    }

    @Test
    fun recognizesPostLinks() {
        listOf("p/ABC", "reel/ABC", "reels/ABC", "tv/ABC", "share/reel/ABC", "some.user/reel/ABC/", "some.user/p/ABC").forEach {
            assertTrue(it, InstagramDownloader.isPostUrl("https://www.instagram.com/$it"))
        }
        listOf("some.user/", "stories/p/123", "reels/audio/123/", "explore/").forEach {
            assertFalse(it, InstagramDownloader.isPostUrl("https://www.instagram.com/$it"))
        }
        assertFalse(InstagramDownloader.isPostUrl("https://example.com/?u=instagram.com/p/ABC"))
    }

    @Test
    fun extractsUrlFromSharedText() {
        assertEquals("https://www.instagram.com/p/ABC/", InstagramDownloader.extractUrl("look at this https://www.instagram.com/p/ABC/ wow"))
        assertEquals("plain", InstagramDownloader.extractUrl(" plain "))
    }

    @Test
    fun recognizesFacebookVideos() {
        assertTrue(InstagramDownloader.isFacebookUrl("https://www.facebook.com/reel/123"))
        assertTrue(InstagramDownloader.isFacebookUrl("https://fb.watch/abc/"))
        assertFalse(InstagramDownloader.isFacebookUrl("https://www.facebook.com/someone"))
    }
}
