package com.novcloud.echo.playback.codec

import androidx.media3.common.C
import com.novcloud.echo.data.OwnFormats
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A synthetic Monkey's Audio 3.99 file framed by hand the way FFmpeg's demuxer frames it (libavformat/ape.c). */
class ApeExtractorTest {
    private val sizes = intArrayOf(1001, 2002, 777)
    private val blocks = 73728 * 4
    private val finalBlocks = 1000
    private val frames = sizes.mapIndexed { i, n -> pattern(n, i + 1) }

    private fun tag(): ByteArray {
        val item = LeWriter().u32(8).u32(0).ascii("REPLAYGAIN_TRACK_GAIN").u8(0).ascii("-6.50 dB")
            .u32(4).u32(0).ascii("Title").u8(0).ascii("Tide").toByteArray()
        return LeWriter().bytes(item).ascii("APETAGEX").u32(2000).u32(item.size + 32L).u32(2).u32(0).zeros(8).toByteArray()
    }

    private fun file(id3: Int = 0, withTag: Boolean = true): ByteArray {
        val w = LeWriter()
        if (id3 > 0) w.ascii("ID3").u8(4).u8(0).u8(0).u8(0).u8(0).u8(0).u8(id3).zeros(id3)
        val junk = w.size
        val first = junk + 52 + 24 + 12
        w.ascii("MAC ").u16(3990).u16(0).u32(52).u32(24).u32(12).u32(0).u32(sizes.sum().toLong()).u32(0).u32(0).zeros(16)
        w.u16(2000).u16(0).u32(blocks.toLong()).u32(finalBlocks.toLong()).u32(3).u16(16).u16(2).u32(44100)
        var at = (first - junk).toLong()
        for (s in sizes) { w.u32(at); at += s }
        frames.forEach { w.bytes(it) }
        if (withTag) w.bytes(tag())
        return w.toByteArray()
    }

    private fun prefix(n: Int, skip: Int) = LeWriter().u32(n.toLong()).u32(skip.toLong()).toByteArray()

    @Test fun framesComeOutAsFfmpegsDemuxerCutsThem() {
        val f = file()
        val x = FakeExtraction(f)
        val e = ApeExtractor()
        assertTrue(e.sniff(x.input(0)))
        e.init(x)
        x.run(e)
        assertEquals(3, x.samples.size)
        assertArrayEquals(prefix(blocks, 0) + f.copyOfRange(88, 88 + 1004), x.samples[0].data)
        assertArrayEquals(prefix(blocks, 1) + f.copyOfRange(1088, 1088 + 2004), x.samples[1].data)
        val tail = f.size - 3091
        val last = ((tail - (tail and 3)) + 3 + 3) and 3.inv()
        assertArrayEquals(prefix(finalBlocks, 3) + f.copyOfRange(3088, minOf(f.size, 3088 + last)), x.samples[2].data)
        assertEquals(listOf(0L, blocks * 1_000_000L / 44100, 2L * blocks * 1_000_000L / 44100), x.samples.map { it.timeUs })
        assertTrue(x.samples.all { it.flags and C.BUFFER_FLAG_KEY_FRAME != 0 })
    }

    @Test fun formatCarriesWhatFfmpegsApeDecoderNeeds() {
        val x = FakeExtraction(file())
        val e = ApeExtractor().apply { init(x) }
        x.run(e, maxSamples = 1)
        val format = x.format!!
        assertEquals(OwnFormats.MIME_APE, format.sampleMimeType)
        assertEquals(2, format.channelCount)
        assertEquals(44100, format.sampleRate)
        assertArrayEquals(byteArrayOf(0x96.toByte(), 0x0F, 0xD0.toByte(), 0x07, 0, 0), format.initializationData[0])
        assertEquals(CodecParams(0, 0, 16), CodecParams.from(format.initializationData[1]))
        assertEquals((2L * blocks + finalBlocks) * 1_000_000L / 44100, x.durationUs)
        assertEquals("ape", Ffmpeg.codecFor(format.sampleMimeType))
        val gains = com.novcloud.echo.playback.audio.ReplayGain.fromMetadata(format.metadata)
        assertEquals(-6.5f, gains.trackGain!!, 1e-6f)
    }

    @Test fun seekingLandsOnTheFrameAtOrBeforeTheTarget() {
        val f = file()
        val x = FakeExtraction(f)
        val e = ApeExtractor().apply { init(x) }
        x.run(e, maxSamples = 1)
        val map = x.seekMap!!
        assertTrue(map.isSeekable)
        val target = blocks * 1_000_000L / 44100 + 2_000_000
        val point = map.getSeekPoints(target).first
        assertEquals(1088L, point.position)
        assertEquals(blocks * 1_000_000L / 44100, point.timeUs)
        x.samples.clear()
        e.seek(point.position, target)
        x.run(e, from = point.position, maxSamples = 1)
        assertArrayEquals(prefix(blocks, 1) + f.copyOfRange(1088, 1088 + 2004), x.samples.single().data)
    }

    @Test fun leadingId3IsSkippedAndAMissingTagIsFine() {
        val f = file(id3 = 20, withTag = false)
        val x = FakeExtraction(f)
        val e = ApeExtractor()
        assertTrue(e.sniff(x.input(0)))
        e.init(x)
        x.run(e)
        assertEquals(3, x.samples.size)
        assertArrayEquals(prefix(blocks, 0) + f.copyOfRange(30 + 88, 30 + 88 + 1004), x.samples[0].data)
        assertEquals(null, x.format!!.metadata)
    }

    @Test fun anUnknownLengthStillPlays() {
        val x = FakeExtraction(file(withTag = false), knownLength = false)
        val e = ApeExtractor().apply { init(x) }
        x.run(e)
        assertEquals(3, x.samples.size)
    }

    @Test fun aBrokenFrameTableIsAMalformedFileNotACrash() {
        val f = file()
        // Second seek-table entry (after the 52-byte descriptor and 24-byte header) points 2 GB into a 4 KB file.
        val bad = f.copyOf().also { b -> LeWriter().u32(0x7FFF_FF00L).toByteArray().copyInto(b, 52 + 24 + 4) }
        val x = FakeExtraction(bad)
        val e = ApeExtractor().apply { init(x) }
        assertThrows(androidx.media3.common.ParserException::class.java) { x.run(e) }
    }

    @Test fun anId3TagClaimingMoreThanTheFileIsNotBuffered() {
        val huge = LeWriter().ascii("ID3").u8(4).u8(0).u8(0).u8(0x7F).u8(0x7F).u8(0x7F).u8(0x7F).zeros(64).toByteArray()
        assertFalse(ApeExtractor().sniff(FakeExtraction(huge).input(0)))
    }

    /** Damaged files (any byte of the header or frames changed, or cut short) end in an IOException, never another throwable. */
    @Test fun damagedFilesOnlyEverFailAsIoErrors() {
        val f = file()
        val rnd = java.util.Random(16)
        repeat(400) { n ->
            val b = if (n % 10 == 9) f.copyOf(rnd.nextInt(f.size)) else f.copyOf().also { b -> repeat(1 + rnd.nextInt(4)) { b[rnd.nextInt(minOf(b.size, 160))] = rnd.nextInt(256).toByte() } }
            val x = FakeExtraction(b)
            val e = ApeExtractor()
            try {
                if (!e.sniff(x.input(0))) return@repeat
                e.init(x)
                x.run(e)
            } catch (_: java.io.IOException) {
            }
        }
    }

    @Test fun otherFilesAreNotTaken() {
        val e = ApeExtractor()
        assertFalse(e.sniff(FakeExtraction("fLaC0000000000000000".toByteArray()).input(0)))
        assertFalse(e.sniff(FakeExtraction(LeWriter().ascii("MAC ").u16(3700).zeros(40).toByteArray()).input(0)))
        assertFalse(AsfExtractor().sniff(FakeExtraction(file()).input(0)))
    }
}
