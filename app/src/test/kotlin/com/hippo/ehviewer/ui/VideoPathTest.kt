package com.hippo.ehviewer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoPathTest {
    @Test
    fun wrapsAtPathSeparatorsAndDots() {
        assertEquals("D:\\\u200Bdir\\\u200Bmovie.\u200Bmkv", breakableVideoPath("D:\\dir\\movie.mkv"))
        assertEquals("/\u200Bmovies/\u200Bseries.\u200B01/", breakableVideoPath("/movies/series.01/"))
        assertEquals("D:", breakableVideoPath("D:"))
    }

    @Test
    fun wrapsAfterCommonFilenameSeparators() {
        for (separator in "-_+,;&|~=@#)]}·–—") {
            assertEquals("a${separator}\u200Bb", breakableVideoPath("a${separator}b"))
        }
    }
}
