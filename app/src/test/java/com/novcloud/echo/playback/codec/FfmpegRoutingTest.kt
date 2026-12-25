package com.novcloud.echo.playback.codec

import com.novcloud.echo.data.OwnFormats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegRoutingTest {
    @Test fun eachOwnMimeTypeHasItsDecoderAndNothingElseIsClaimed() {
        assertEquals("ape", Ffmpeg.codecFor(OwnFormats.MIME_APE))
        assertEquals("wmav1", Ffmpeg.codecFor(AsfInfo.mimeFor(AsfInfo.WMAV1)))
        assertEquals("wmav2", Ffmpeg.codecFor(AsfInfo.mimeFor(AsfInfo.WMAV2)))
        assertEquals("wmapro", Ffmpeg.codecFor(AsfInfo.mimeFor(AsfInfo.WMAPRO)))
        assertEquals("wmalossless", Ffmpeg.codecFor(AsfInfo.mimeFor(AsfInfo.WMALOSSLESS)))
        assertNull(AsfInfo.mimeFor(0x0A))
        for (m in listOf("audio/mpeg", "audio/flac", "audio/mp4a-latm", "audio/opus", "audio/vorbis", "audio/raw", null)) assertNull(m, Ffmpeg.codecFor(m))
    }

    @Test fun withoutTheLibraryNothingIsClaimed() {
        assertFalse(Ffmpeg.available)
        assertFalse(Ffmpeg.has("ape"))
    }

    @Test fun filesAreRecognisedByExtension() {
        assertTrue(OwnFormats.decoded("/music/A/01 Tide.APE"))
        assertTrue(OwnFormats.decoded("Song.wma"))
        assertTrue(OwnFormats.decoded("x.asf"))
        assertFalse(OwnFormats.decoded("/music/ape/song.flac"))
        assertFalse(OwnFormats.decoded("noextension"))
        assertEquals(OwnFormats.MIME_APE, OwnFormats.mime("a.ape"))
        assertEquals(OwnFormats.MIME_WMA, OwnFormats.mime("a.WMA"))
        assertEquals("", OwnFormats.mime("a.mp3"))
    }

    @Test fun trimmingAfterASeekFindsTheFirstFrameAtTheTarget() {
        assertEquals(0, SeekTrim.firstFrameAtOrAfterStart(100) { true })
        assertEquals(100, SeekTrim.firstFrameAtOrAfterStart(100) { false })
        assertEquals(37, SeekTrim.firstFrameAtOrAfterStart(100) { it >= 37 })
        assertEquals(294_911, SeekTrim.firstFrameAtOrAfterStart(294_912) { it >= 294_911 })
    }

    @Test fun codecParamsSurviveTheirBytes() {
        val p = CodecParams(4459, 192_000, 24)
        assertEquals(p, CodecParams.from(p.toBytes()))
        assertEquals(CodecParams(0, 0, 0), CodecParams.from(null))
        assertEquals(CodecParams(0, 0, 0), CodecParams.from(ByteArray(3)))
    }
}
