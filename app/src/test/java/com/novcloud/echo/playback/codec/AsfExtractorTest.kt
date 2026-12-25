package com.novcloud.echo.playback.codec

import com.novcloud.echo.data.tags.Asf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A synthetic WMA file: header objects, then data packets with multiple, single-continuation and compressed payloads. */
class AsfExtractorTest {
    private val packetSize = 256
    private val object0 = pattern(150, 3)
    private val subs = listOf(pattern(10, 5), pattern(10, 7))

    private fun obj(guid: String, body: ByteArray) = LeWriter().bytes(Asf.guid(guid)).u64(24L + body.size).bytes(body).toByteArray()

    private fun utf16(s: String) = (s + "\u0000").toByteArray(Charsets.UTF_16LE)

    private fun header(): ByteArray {
        val fileProps = LeWriter().zeros(16).u64(0).u64(0).u64(2).u64(10_000_000L * 63).u64(0).u64(3000).u32(2).u32(packetSize.toLong()).u32(packetSize.toLong()).u32(128000).toByteArray()
        val wave = LeWriter().u16(0x161).u16(2).u32(44100).u32(16000).u16(100).u16(16).u16(6).bytes(byteArrayOf(0, 0, 0x1F, 0, 0, 0)).toByteArray()
        val spread = LeWriter().u8(1).u16(100).u16(100).u16(1).u8(0).toByteArray()
        val streamProps = LeWriter().bytes(Asf.guid("F8699E40-5B4D-11CF-A8FD-00805F5C442B")).bytes(Asf.guid("BFC3CD50-618F-11CF-8BB2-00AA00B4E220"))
            .u64(0).u32(wave.size.toLong()).u32(spread.size.toLong()).u16(1).u32(0).bytes(wave).bytes(spread).toByteArray()
        val name = utf16("REPLAYGAIN_TRACK_GAIN")
        val value = utf16("-3.20 dB")
        val ext = LeWriter().u16(1).u16(name.size).bytes(name).u16(0).u16(value.size).bytes(value).toByteArray()
        val children = obj("8CABDCA1-A947-11CF-8EE4-00C00C205365", fileProps) +
            obj("B7DC0791-A9B7-11CF-8EE6-00C00C205365", streamProps) +
            obj("D2D0A440-E307-11D2-97F0-00A0C95EA850", ext)
        return LeWriter().bytes(Asf.guid("75B22630-668E-11CF-A6D9-00AA0062CE6C")).u64(30L + children.size).u32(3).u8(1).u8(2).bytes(children).toByteArray()
    }

    private fun pad(w: LeWriter, start: Int): ByteArray {
        val b = w.toByteArray()
        return b + ByteArray(packetSize - (b.size - start).coerceAtMost(packetSize))
    }

    private fun packets(): ByteArray {
        val p1 = LeWriter().u8(0x82).u16(0).u8(0x09).u8(0x5D)
        val p1body = LeWriter()
            .u8(0x81).u8(0).u32(0).u8(8).u32(150).u32(3000).u16(100).bytes(object0.copyOfRange(0, 100))
            .u8(0x02).u8(0).u32(0).u8(8).u32(20).u32(3000).u16(20).bytes(pattern(20, 9))
            .toByteArray()
        val p1padding = packetSize - (5 + 1 + 6 + 1 + p1body.size)
        p1.u8(p1padding).u32(3000).u16(46).u8(0x82).bytes(p1body).zeros(p1padding)
        val compressed = LeWriter().u8(10).bytes(subs[0]).u8(10).bytes(subs[1]).toByteArray()
        val p2body = LeWriter()
            .u8(0x01).u8(0).u32(100).u8(8).u32(150).u32(3000).u16(50).bytes(object0.copyOfRange(100, 150))
            .u8(0x01).u8(1).u32(3046).u8(1).u8(23).u16(compressed.size).bytes(compressed)
            .toByteArray()
        val p2 = LeWriter().u8(0x09).u8(0x5D)
        val p2padding = packetSize - (2 + 1 + 6 + 1 + p2body.size)
        p2.u8(p2padding).u32(3046).u16(46).u8(0x82).bytes(p2body).zeros(p2padding)
        val a = p1.toByteArray()
        val b = p2.toByteArray()
        check(a.size == packetSize && b.size == packetSize) { "${a.size} ${b.size}" }
        return a + b
    }

    private fun file(): ByteArray {
        val data = packets()
        val dataObj = LeWriter().bytes(Asf.guid("75B22636-668E-11CF-A6D9-00AA0062CE6C")).u64(50L + data.size).zeros(16).u64(2).u8(1).u8(1).bytes(data).toByteArray()
        return header() + dataObj
    }

    @Test fun payloadsBecomeWholeMediaObjectsTimedAfterThePreroll() {
        val x = FakeExtraction(file())
        val e = AsfExtractor()
        assertTrue(e.sniff(x.input(0)))
        e.init(x)
        x.run(e)
        assertEquals(3, x.samples.size)
        assertArrayEquals(object0, x.samples[0].data)
        assertArrayEquals(subs[0], x.samples[1].data)
        assertArrayEquals(subs[1], x.samples[2].data)
        assertEquals(listOf(0L, 46_000L, 69_000L), x.samples.map { it.timeUs })
    }

    @Test fun formatCarriesTheWaveFormat() {
        val x = FakeExtraction(file())
        val e = AsfExtractor().apply { init(x) }
        x.run(e, maxSamples = 1)
        val f = x.format!!
        assertEquals(AsfInfo.MIME_WMAV2, f.sampleMimeType)
        assertEquals("wmav2", Ffmpeg.codecFor(f.sampleMimeType))
        assertEquals(2, f.channelCount)
        assertEquals(44100, f.sampleRate)
        assertArrayEquals(byteArrayOf(0, 0, 0x1F, 0, 0, 0), f.initializationData[0])
        assertEquals(CodecParams(100, 128000, 16), CodecParams.from(f.initializationData[1]))
        assertEquals(60_000_000L, x.durationUs)
        assertEquals(-3.2f, com.novcloud.echo.playback.audio.ReplayGain.fromMetadata(f.metadata).trackGain!!, 1e-6f)
    }

    @Test fun seekingPicksThePacketAtTheSameFractionAndDropsPartObjects() {
        val f = file()
        val x = FakeExtraction(f)
        val e = AsfExtractor().apply { init(x) }
        x.run(e, maxSamples = 1)
        val point = x.seekMap!!.getSeekPoints(45_000_000).first
        val dataStart = f.size - 2L * packetSize
        assertEquals(dataStart + packetSize, point.position)
        x.samples.clear()
        e.seek(point.position, 45_000_000)
        x.run(e, from = point.position)
        assertEquals(2, x.samples.size)
        assertArrayEquals(subs[0], x.samples[0].data)
    }

    @Test fun spreadAudioIsDescrambled() {
        val info = AsfInfo(1, 0x161, 2, 44100, 128000, 4, 16, ByteArray(0), 256, 1, 0, 0, 0, span = 2, spanPacketSize = 4, spanChunkSize = 2, gains = null)
        val scrambled = byteArrayOf(0, 1, 4, 5, 2, 3, 6, 7)
        assertArrayEquals(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7), info.descramble(scrambled))
        assertArrayEquals(byteArrayOf(9, 9, 9), info.descramble(byteArrayOf(9, 9, 9)))
    }

    /** Damaged files (any byte changed, or cut short) end in an IOException or skip a packet, never another throwable. */
    @Test fun damagedFilesOnlyEverFailAsIoErrors() {
        val f = file()
        val rnd = java.util.Random(16)
        repeat(600) { n ->
            val b = if (n % 10 == 9) f.copyOf(rnd.nextInt(f.size)) else f.copyOf().also { b -> repeat(1 + rnd.nextInt(6)) { b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte() } }
            val x = FakeExtraction(b)
            val e = AsfExtractor()
            try {
                if (!e.sniff(x.input(0))) return@repeat
                e.init(x)
                x.run(e)
            } catch (_: java.io.IOException) {
            }
        }
    }

    @Test fun anAbsurdObjectSizeIsDroppedNotAllocated() {
        val a = AsfAssembler()
        var emitted = 0
        a.add(0, 0, Int.MAX_VALUE, 0, ByteArray(10), 0, 10) { _, _ -> emitted++ }
        a.add(1, 0, 4, 0, ByteArray(4), 0, 4) { _, _ -> emitted++ }
        assertEquals(1, emitted)
    }

    @Test fun otherFilesAreNotTaken() {
        assertFalse(AsfExtractor().sniff(FakeExtraction("ID3\u0004\u0000\u0000\u0000\u0000\u0000\u0000xxxxxxxxxx".toByteArray()).input(0)))
        assertFalse(ApeExtractor().sniff(FakeExtraction(file()).input(0)))
    }
}
