package com.novcloud.echo.playback.codec

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import com.novcloud.echo.data.OwnFormats
import java.io.EOFException

/**
 * Monkey's Audio (.ape), versions 3.80–3.99, read the way FFmpeg's demuxer (libavformat/ape.c) frames it so FFmpeg's
 * decoder can take each frame: an 8-byte prefix (block count, bit skip) and the frame's bytes, aligned to 4 bytes from
 * the first frame. Every frame is a seek point. An APEv2 tag at the end supplies ReplayGain.
 */
class ApeExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var header: ApeHeader? = null
    private var state = State.Header
    private var frame = 0
    private var frameRead = -1
    private var gains: Metadata? = null
    private var length = C.LENGTH_UNSET.toLong()
    private var tagSize = 0

    private enum class State { Header, TagFooter, TagBody, Frames }

    override fun sniff(input: ExtractorInput): Boolean {
        val start = Id3.skip(input, peek = true) ?: return false
        val magic = ByteArray(6)
        if (!input.peekFully(magic, 0, 6, true)) return false
        input.resetPeekPosition()
        if (magic[0] != 'M'.code.toByte() || magic[1] != 'A'.code.toByte() || magic[2] != 'C'.code.toByte() || magic[3] != ' '.code.toByte()) return false
        val version = (magic[4].toInt() and 0xFF) or ((magic[5].toInt() and 0xFF) shl 8)
        return start >= 0 && version in ApeHeader.MIN_VERSION..ApeHeader.MAX_VERSION
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        when (state) {
            State.Header -> {
                val junk = Id3.skip(input, peek = false) ?: throw ParserException.createForMalformedContainer("APE: unreadable ID3", null)
                length = input.length
                val h = ApeHeader.read(input, junk, length)
                header = h
                if (length > 0) {
                    state = State.TagFooter
                    seekPosition.position = maxOf(0, length - ApeTag.FOOTER_SEARCH)
                    return Extractor.RESULT_SEEK
                }
                publish(h)
                state = State.Frames
            }
            State.TagFooter -> {
                val tail = ByteArray((length - input.position).toInt())
                input.readFully(tail, 0, tail.size)
                val found = ApeTag.footer(tail, length)
                if (found == null) {
                    finishTag(null)
                } else {
                    state = State.TagBody
                    seekPosition.position = found.first
                    tagSize = found.second
                    return Extractor.RESULT_SEEK
                }
            }
            State.TagBody -> {
                val body = ByteArray(tagSize)
                input.readFully(body, 0, tagSize)
                finishTag(ApeTag.replayGain(body))
            }
            State.Frames -> return readFrame(input, seekPosition)
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun finishTag(metadata: Metadata?) {
        gains = metadata
        publish(header!!)
        state = State.Frames
    }

    private fun publish(h: ApeHeader) {
        track.format(
            Format.Builder()
                .setSampleMimeType(OwnFormats.MIME_APE)
                .setChannelCount(h.channels)
                .setSampleRate(h.sampleRate)
                .setMaxInputSize(h.maxFrameSize + PREFIX)
                .setInitializationData(listOf(h.extraData(), CodecParams(0, 0, h.bitsPerSample).toBytes()))
                .setMetadata(gains)
                .build(),
        )
        track.durationUs(h.durationUs)
        output.seekMap(ApeSeekMap(h))
    }

    private fun readFrame(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val h = header!!
        if (frame >= h.frames.size) return Extractor.RESULT_END_OF_INPUT
        val f = h.frames[frame]
        if (frameRead < 0) {
            if (input.position != f.pos) {
                seekPosition.position = f.pos
                return Extractor.RESULT_SEEK
            }
            val prefix = ParsableByteArray(PREFIX)
            prefix.data[0] = f.blocks.toByte(); prefix.data[1] = (f.blocks shr 8).toByte(); prefix.data[2] = (f.blocks shr 16).toByte(); prefix.data[3] = (f.blocks ushr 24).toByte()
            prefix.data[4] = f.skip.toByte(); prefix.data[5] = (f.skip shr 8).toByte(); prefix.data[6] = (f.skip shr 16).toByte(); prefix.data[7] = (f.skip ushr 24).toByte()
            track.sampleData(prefix, PREFIX)
            frameRead = 0
        }
        while (frameRead < f.size) {
            val n = track.sampleData(input, f.size - frameRead, true)
            if (n == C.RESULT_END_OF_INPUT) break
            frameRead += n
        }
        track.sampleMetadata(h.timeUs(frame), C.BUFFER_FLAG_KEY_FRAME, frameRead + PREFIX, 0, null)
        frameRead = -1
        frame++
        return if (frame >= h.frames.size) Extractor.RESULT_END_OF_INPUT else Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        frameRead = -1
        val h = header ?: return
        if (state != State.Frames) return
        frame = h.frameAt(position)
    }

    override fun release() = Unit

    private class ApeSeekMap(private val h: ApeHeader) : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = h.durationUs
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val i = h.frameForTime(timeUs)
            val here = SeekPoint(h.timeUs(i), h.frames[i].pos)
            if (h.timeUs(i) >= timeUs || i + 1 >= h.frames.size) return SeekMap.SeekPoints(here)
            return SeekMap.SeekPoints(here, SeekPoint(h.timeUs(i + 1), h.frames[i + 1].pos))
        }
    }

    companion object {
        const val PREFIX = 8
    }
}

/** One APE frame as FFmpeg's decoder takes it: where it starts (aligned), how many bytes, its block count and bit skip. */
data class ApeFrame(val pos: Long, val size: Int, val blocks: Int, val skip: Int)

/** The header of an APE file and its frame table, computed as libavformat/ape.c does. */
class ApeHeader(
    val version: Int,
    val compression: Int,
    val flags: Int,
    val blocksPerFrame: Int,
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val totalSamples: Long,
    val frames: List<ApeFrame>,
) {
    val durationUs: Long get() = totalSamples * C.MICROS_PER_SECOND / sampleRate
    val maxFrameSize: Int get() = frames.maxOf { it.size }

    fun timeUs(frame: Int): Long = frame.toLong() * blocksPerFrame * C.MICROS_PER_SECOND / sampleRate

    fun frameForTime(timeUs: Long): Int =
        (timeUs.coerceAtLeast(0) * sampleRate / C.MICROS_PER_SECOND / blocksPerFrame).coerceIn(0, frames.size - 1L).toInt()

    /** The frame starting at [position], or the last one starting before it. */
    fun frameAt(position: Long): Int {
        var lo = 0
        var hi = frames.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (frames[mid].pos <= position) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** FFmpeg's APE extradata: file version, compression level, format flags (16-bit little-endian each). */
    fun extraData() = byteArrayOf(
        version.toByte(), (version shr 8).toByte(), compression.toByte(), (compression shr 8).toByte(), flags.toByte(), (flags shr 8).toByte(),
    )

    companion object {
        const val MIN_VERSION = 3800
        const val MAX_VERSION = 3990
        private const val FLAG_8_BIT = 1
        private const val FLAG_PEAK_LEVEL = 4
        private const val FLAG_24_BIT = 8
        private const val FLAG_SEEK_ELEMENTS = 16
        private const val FLAG_CREATE_WAV_HEADER = 32
        /** A 3.99 frame is 6.7 s and an old 9216-block frame 0.2 s; a million frames is days of audio either way. */
        private const val MAX_FRAMES = 1 shl 20
        private const val MAX_BLOCKS = 1L shl 22
        private const val MAX_RATE = 768_000L
        private const val MAX_HEADER_PART = 1L shl 20
        /** An uncompressed 3.99 frame (294912 blocks, 2 ch, 24 bit) is 1.7 MB; a frame far past that is a broken table. */
        private const val MAX_FRAME_BYTES = 16L shl 20

        /**
         * Reads from [input] positioned at "MAC " ([junk] bytes into the file); [length] is the file's size or unset.
         * Anything out of range in a damaged file is a malformed-container error, never an index or allocation crash.
         */
        fun read(input: ExtractorInput, junk: Long, length: Long): ApeHeader = try {
            parse(input, junk, length)
        } catch (e: RuntimeException) {
            throw ParserException.createForMalformedContainer("APE: unreadable header", e)
        }

        private fun parse(input: ExtractorInput, junk: Long, length: Long): ApeHeader {
            val r = Le(input)
            if (r.u32() != 0x2043414DL) throw malformed("no MAC tag")
            val version = r.u16()
            if (version !in MIN_VERSION..MAX_VERSION) throw malformed("version $version")
            val descriptorLength: Long
            val headerLength: Long
            var seekTableLength: Long
            val wavHeaderLength: Long
            val wavTailLength: Long
            val compression: Int
            val flags: Int
            val blocksPerFrame: Long
            val finalFrameBlocks: Long
            val totalFrames: Long
            val bps: Int
            val channels: Int
            val sampleRate: Long
            if (version >= 3980) {
                r.u16()
                descriptorLength = r.u32()
                headerLength = r.u32()
                seekTableLength = r.u32()
                wavHeaderLength = r.u32()
                r.u32(); r.u32()
                wavTailLength = r.u32()
                r.skip(16)
                if (descriptorLength !in 52..MAX_HEADER_PART || headerLength !in 24..MAX_HEADER_PART) throw malformed("descriptor $descriptorLength header $headerLength")
                if (descriptorLength > 52) r.skip((descriptorLength - 52).toInt())
                compression = r.u16()
                flags = r.u16()
                blocksPerFrame = r.u32()
                finalFrameBlocks = r.u32()
                totalFrames = r.u32()
                bps = r.u16()
                channels = r.u16()
                sampleRate = r.u32()
            } else {
                descriptorLength = 0
                var hl = 32L
                compression = r.u16()
                flags = r.u16()
                channels = r.u16()
                sampleRate = r.u32()
                wavHeaderLength = r.u32()
                wavTailLength = r.u32()
                totalFrames = r.u32()
                finalFrameBlocks = r.u32()
                if (flags and FLAG_PEAK_LEVEL != 0) { r.skip(4); hl += 4 }
                if (flags and FLAG_SEEK_ELEMENTS != 0) { seekTableLength = r.u32() * 4; hl += 4 } else seekTableLength = totalFrames * 4
                headerLength = hl
                bps = when {
                    flags and FLAG_8_BIT != 0 -> 8
                    flags and FLAG_24_BIT != 0 -> 24
                    else -> 16
                }
                blocksPerFrame = when {
                    version >= 3950 -> 73728L * 4
                    version >= 3900 || compression >= 4000 -> 73728L
                    else -> 9216L
                }
                if (wavHeaderLength > MAX_HEADER_PART) throw malformed("wav header $wavHeaderLength")
                if (flags and FLAG_CREATE_WAV_HEADER == 0) r.skip(wavHeaderLength.toInt())
            }
            if (wavHeaderLength > MAX_HEADER_PART || wavTailLength < 0) throw malformed("wav header $wavHeaderLength")
            if (totalFrames <= 0 || totalFrames > MAX_FRAMES) throw malformed("frames $totalFrames")
            if (seekTableLength / 4 < totalFrames || seekTableLength > 8L * MAX_FRAMES || length > 0 && seekTableLength > length) {
                throw malformed("seek table $seekTableLength for $totalFrames frames")
            }
            if (channels !in 1..2 || sampleRate !in 1..MAX_RATE || blocksPerFrame !in 1..MAX_BLOCKS || bps !in setOf(8, 16, 24)) throw malformed("format $channels ch $sampleRate Hz $bps bit")
            if (finalFrameBlocks !in 0..blocksPerFrame) throw malformed("final frame $finalFrameBlocks of $blocksPerFrame blocks")
            val n = totalFrames.toInt()
            var firstFrame = junk + descriptorLength + headerLength + seekTableLength + wavHeaderLength
            if (version < 3810) firstFrame += n
            val pos = LongArray(n)
            val size = LongArray(n)
            val skip = IntArray(n)
            pos[0] = firstFrame
            r.u32()
            for (i in 1 until n) {
                pos[i] = r.u32() + junk
                size[i - 1] = pos[i] - pos[i - 1]
                skip[i] = ((pos[i] - pos[0]) and 3).toInt()
            }
            r.skip(((seekTableLength / 4 - n) * 4).toInt())
            var finalSize = 0L
            if (length > 0) {
                finalSize = length - pos[n - 1] - wavTailLength
                finalSize -= finalSize and 3
            }
            if (length <= 0 || finalSize <= 0) finalSize = finalFrameBlocks * 8
            size[n - 1] = finalSize
            for (i in 0 until n) {
                if (skip[i] != 0) {
                    pos[i] -= skip[i]
                    size[i] += skip[i]
                }
                if (size[i] <= 0 || size[i] > MAX_FRAME_BYTES) throw malformed("frame $i size ${size[i]}")
                size[i] = (size[i] + 3) and 3L.inv()
            }
            if (version < 3810) {
                for (i in 0 until n) {
                    val bits = r.u8()
                    if (i > 0 && bits != 0) size[i - 1] += 4
                    skip[i] = (skip[i] shl 3) + bits
                }
            }
            val total = finalFrameBlocks + blocksPerFrame * (n - 1)
            val frames = List(n) { i -> ApeFrame(pos[i], size[i].toInt(), if (i == n - 1) finalFrameBlocks.toInt() else blocksPerFrame.toInt(), skip[i]) }
            return ApeHeader(version, compression, flags, blocksPerFrame.toInt(), channels, sampleRate.toInt(), bps, total, frames)
        }

        private fun malformed(why: String) = ParserException.createForMalformedContainer("APE: $why", null)
    }
}

/** Little-endian reads straight from an extractor input. */
internal class Le(private val input: ExtractorInput) {
    private val b = ByteArray(4)
    fun u8(): Int { input.readFully(b, 0, 1); return b[0].toInt() and 0xFF }
    fun u16(): Int { input.readFully(b, 0, 2); return (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) }
    fun u32(): Long { input.readFully(b, 0, 4); return ((b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8) or ((b[2].toLong() and 0xFF) shl 16) or ((b[3].toLong() and 0xFF) shl 24)) }
    fun skip(n: Int) { if (n > 0) input.skipFully(n) }
}

/** ID3v2 tags some tools put in front of APE files. */
internal object Id3 {
    /** Skips (or with [peek], peeks past) any ID3v2 tags at the start; returns the offset after them, or null on a broken tag. */
    fun skip(input: ExtractorInput, peek: Boolean): Long? {
        var offset = 0L
        val head = ByteArray(10)
        while (true) {
            val ok = try { input.peekFully(head, 0, 10, true) } catch (_: EOFException) { false }
            if (!ok || head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) break
            if (head.sliceArray(6..9).any { it.toInt() and 0x80 != 0 }) return null
            val body = (head[6].toInt() shl 21) or (head[7].toInt() shl 14) or (head[8].toInt() shl 7) or head[9].toInt()
            val total = 10 + body + if (head[5].toInt() and 0x10 != 0) 10 else 0
            // Peeking buffers what it passes over; a tag claiming more than the file holds is broken, not something to buffer.
            if (input.length != C.LENGTH_UNSET.toLong() && input.peekPosition + total - 10 > input.length) {
                input.resetPeekPosition()
                return null
            }
            input.advancePeekPosition(total - 10)
            offset += total
        }
        input.resetPeekPosition()
        if (peek) {
            if (offset > 0) input.advancePeekPosition(offset.toInt())
        } else if (offset > 0) input.skipFully(offset.toInt())
        return offset
    }
}

/** The ReplayGain items of an APEv2 tag, as the Vorbis comments the ReplayGain sink reads. */
internal object ApeTag {
    const val FOOTER = 32
    /** The footer sits at the very end or just before a 128-byte ID3v1 tag. */
    const val FOOTER_SEARCH = 128L + FOOTER
    private const val MAX_TAG = 1 shl 20

    /** Where the tag's items start and how many bytes they take, found in [tail] (the last bytes of a file of [length]). */
    fun footer(tail: ByteArray, length: Long): Pair<Long, Int>? {
        for (end in listOf(tail.size, tail.size - 128)) {
            val at = end - FOOTER
            if (at < 0) continue
            if (String(tail, at, 8, Charsets.ISO_8859_1) != "APETAGEX") continue
            val size = le32(tail, at + 12)
            if (size < FOOTER || size > MAX_TAG) return null
            val fileEnd = length - (tail.size - end)
            val start = fileEnd - size
            if (start < 0) return null
            return start to (size - FOOTER).toInt()
        }
        return null
    }

    fun replayGain(items: ByteArray): Metadata? {
        val out = ArrayList<Metadata.Entry>()
        var i = 0
        while (i + 8 < items.size) {
            val size = le32(items, i).toInt()
            val flags = le32(items, i + 4)
            var k = i + 8
            while (k < items.size && items[k] != 0.toByte()) k++
            if (k >= items.size || size < 0 || k + 1 + size > items.size) break
            val key = String(items, i + 8, k - i - 8, Charsets.ISO_8859_1)
            if (flags and 6 == 0L && (key.startsWith("REPLAYGAIN_", ignoreCase = true) || key.startsWith("R128_", ignoreCase = true))) {
                out += androidx.media3.extractor.metadata.vorbis.VorbisComment(key.uppercase(), String(items, k + 1, size, Charsets.UTF_8))
            }
            i = k + 1 + size
        }
        return if (out.isEmpty()) null else Metadata(out)
    }

    private fun le32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
}

/** What FFmpeg's decoders need besides extradata, carried to the decoder as a format's second initialization entry. */
data class CodecParams(val blockAlign: Int, val bitRate: Int, val bitsPerSample: Int) {
    fun toBytes(): ByteArray = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(blockAlign).putInt(bitRate).putInt(bitsPerSample).array()

    companion object {
        fun from(b: ByteArray?): CodecParams {
            if (b == null || b.size < 12) return CodecParams(0, 0, 0)
            val buf = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            return CodecParams(buf.int, buf.int, buf.int)
        }
    }
}
