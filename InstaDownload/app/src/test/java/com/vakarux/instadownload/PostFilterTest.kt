package com.vakarux.instadownload

import org.junit.Assert.assertEquals
import org.junit.Test

class PostFilterTest {
    private val posts = listOf(
        ProfilePost("a", PostType.PHOTO, 100, "Summer trip", null, 1),
        ProfilePost("b", PostType.VIDEO, 200, "winter", null, 1),
    )

    private fun codes(filter: PostFilter) = filter.apply(posts).map { it.code }

    @Test
    fun filtersByType() = assertEquals(listOf("b"), codes(PostFilter(types = setOf(PostType.VIDEO))))

    @Test
    fun filtersByCaptionIgnoringCase() = assertEquals(listOf("a"), codes(PostFilter(caption = " summer ")))

    @Test
    fun endDateIsExclusive() = assertEquals(listOf("a"), codes(PostFilter(fromSec = 100, toSec = 200)))
}
