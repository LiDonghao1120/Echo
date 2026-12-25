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
import com.novcloud.echo.data.tags.Asf

/**
 * The audio stream of an ASF file (.wma): its WAVEFORMATEX becomes the format and each media object (one or more
 * WMA blocks) a sample, reassembled from payloads, descrambled when the stream spreads its data, timed by presentation
 * time minus preroll as FFmpeg's asf demuxer does. Seeking jumps to the data packet at the same fraction of the file.
 */
class AsfExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var info: AsfInfo? = null
    private var packet = ByteArray(0)
    private var packetIndex = 0L
    private val assembly = AsfAssembler()
    private var badPackets = 0

    override fun sniff(input: ExtractorInput): Boolean {
        val head = ByteArray(16)
        if (!input.peekFully(head, 0, 16, true)) return false
        return Asf.isAsf(head)
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val i = info ?: return readHeader(input).let { Extractor.RESULT_CONTINUE }
        if (i.totalPackets > 0 && packetIndex >= i.totalPackets) return Extractor.RESULT_END_OF_INPUT
        val at = i.dataStart + packetIndex * i.packetSize
        if (input.position != at) {
            seekPosition.position = at
            return Extractor.RESULT_SEEK
        }
        if (!input.readFully(packet, 0, i.packetSize, true)) return Extractor.RESULT_END_OF_INPUT
        packetIndex++
        try {
            AsfPackets.parse(packet, i.packetSize) { stream, objectNumber, offset, objectSize, timeMs, data, from, len ->
                if (stream == i.streamNumber) assembly.add(objectNumber, offset, objectSize, timeMs, data, from, len, ::emit)
            }
        } catch (e: IndexOutOfBoundsException) {
            // A damaged packet: drop it and whatever object it was continuing, and play on from the next one.
            assembly.reset()
            if (badPackets++ == 0) com.novcloud.echo.diag.DiagLog.w("EchoCodec", "ASF: skipped a damaged data packet at ${at}: ${e.message}")
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun emit(timeMs: Long, data: ByteArray) {
        val i = info ?: return
        val out = i.descramble(data)
        track.sampleData(ParsableByteArray(out), out.size)
        track.sampleMetadata((timeMs - i.prerollMs).coerceAtLeast(0) * 1000, C.BUFFER_FLAG_KEY_FRAME, out.size, 0, null)
    }

    private fun readHeader(input: ExtractorInput) {
        val i = AsfInfo.read(input)
        info = i
        packet = ByteArray(i.packetSize)
        track.format(
            Format.Builder()
                .setSampleMimeType(i.mimeType)
                .setChannelCount(i.channels)
                .setSampleRate(i.sampleRate)
                .setAverageBitrate(i.bitRate)
                .setMaxInputSize(maxOf(i.packetSize, i.blockAlign) * 4)
                .setInitializationData(listOf(i.extraData, CodecParams(i.blockAlign, i.bitRate, i.bitsPerSample).toBytes()))
                .setMetadata(i.gains)
                .build(),
        )
        if (i.durationUs > 0) track.durationUs(i.durationUs)
        output.seekMap(AsfSeekMap(i))
    }

    override fun seek(position: Long, timeUs: Long) {
        assembly.reset()
        val i = info ?: return
        packetIndex = ((position - i.dataStart) / i.packetSize).coerceAtLeast(0)
    }

    override fun release() = Unit

    private class AsfSeekMap(private val i: AsfInfo) : SeekMap {
        override fun isSeekable() = i.durationUs > 0 && i.totalPackets > 0
        override fun getDurationUs() = if (i.durationUs > 0) i.durationUs else C.TIME_UNSET
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            if (!isSeekable()) return SeekMap.SeekPoints(SeekPoint(0, i.dataStart))
            val p = (timeUs.coerceIn(0, i.durationUs).toDouble() / i.durationUs * i.totalPackets).toLong().coerceIn(0, i.totalPackets - 1)
            return SeekMap.SeekPoints(SeekPoint(p * i.durationUs / i.totalPackets, i.dataStart + p * i.packetSize))
        }
    }
}

/** What the ASF header says about the file and its first audio stream. */
class AsfInfo(
    val streamNumber: Int,
    val formatTag: Int,
    val channels: Int,
    val sampleRate: Int,
    val bitRate: Int,
    val blockAlign: Int,
    val bitsPerSample: Int,
    val extraData: ByteArray,
    val packetSize: Int,
    val totalPackets: Long,
    val dataStart: Long,
    val prerollMs: Long,
    val durationUs: Long,
    val span: Int,
    val spanPacketSize: Int,
    val spanChunkSize: Int,
    val gains: Metadata?,
) {
    val mimeType: String get() = mimeFor(formatTag) ?: throw ParserException.createForMalformedContainer("ASF: audio format 0x${formatTag.toString(16)}", null)

    /** Undoes the audio spread (FFmpeg asfdec_f.c): chunks were written column by column across [span] rows. */
    fun descramble(data: ByteArray): ByteArray {
        if (span <= 1 || data.size != spanPacketSize * span) return data
        val out = ByteArray(data.size)
        var offset = 0
        while (offset + spanChunkSize <= data.size) {
            val off = offset / spanChunkSize
            val row = off / span
            val col = off % span
            val idx = row + col * spanPacketSize / spanChunkSize
            System.arraycopy(data, idx * spanChunkSize, out, offset, spanChunkSize)
            offset += spanChunkSize
        }
        return out
    }

    companion object {
        const val WMAV1 = 0x160
        const val WMAV2 = 0x161
        const val WMAPRO = 0x162
        const val WMALOSSLESS = 0x163

        private val HEADER_EXTENSION = Asf.guid("5FBF03B5-A92E-11CF-8EE3-00C00C205365")
        private val FILE_PROPERTIES = Asf.guid("8CABDCA1-A947-11CF-8EE4-00C00C205365")
        private val STREAM_PROPERTIES = Asf.guid("B7DC0791-A9B7-11CF-8EE6-00C00C205365")
        private val EXTENDED_STREAM_PROPERTIES = Asf.guid("14E6A5CB-C672-4332-8399-A96952065B5A")
        private val EXTENDED_CONTENT = Asf.guid("D2D0A440-E307-11D2-97F0-00A0C95EA850")
        private val AUDIO = Asf.guid("F8699E40-5B4D-11CF-A8FD-00805F5C442B")
        private val AUDIO_SPREAD = Asf.guid("BFC3CD50-618F-11CF-8BB2-00AA00B4E220")
        private val DATA = Asf.guid("75B22636-668E-11CF-A6D9-00AA0062CE6C")
        private const val MAX_HEADER = 32 shl 20
        private const val MIN_PACKET = 16L
        private const val MAX_PACKET = 1L shl 20

        fun mimeFor(tag: Int): String? = when (tag) {
            WMAV1 -> MIME_WMAV1
            WMAV2 -> MIME_WMAV2
            WMAPRO -> MIME_WMAPRO
            WMALOSSLESS -> MIME_WMALOSSLESS
            else -> null
        }

        const val MIME_WMAV1 = "audio/x-ms-wma-v1"
        const val MIME_WMAV2 = com.novcloud.echo.data.OwnFormats.MIME_WMA
        const val MIME_WMAPRO = "audio/x-ms-wma-pro"
        const val MIME_WMALOSSLESS = "audio/x-ms-wma-lossless"

        /** The header, or a malformed-container error for anything out of range in a damaged file (never an index crash). */
        fun read(input: ExtractorInput): AsfInfo = try {
            parse(input)
        } catch (e: RuntimeException) {
            throw ParserException.createForMalformedContainer("ASF: unreadable header", e)
        }

        private fun parse(input: ExtractorInput): AsfInfo {
            val top = ByteArray(30)
            input.readFully(top, 0, 30)
            if (!Asf.isAsf(top)) throw malformed("no header object")
            val headerSize = le64(top, 16)
            if (headerSize < 30 || headerSize > MAX_HEADER || input.length != C.LENGTH_UNSET.toLong() && headerSize > input.length) throw malformed("header size $headerSize")
            val h = ByteArray((headerSize - 30).toInt())
            input.readFully(h, 0, h.size)
            val b = Builder()
            objects(h, 0, h.size) { id, at, end -> b.child(h, id, at, end) }
            val data = ByteArray(50)
            input.readFully(data, 0, 50)
            if (!data.copyOf(16).contentEquals(DATA)) throw malformed("no data object after the header")
            return b.build(totalPacketsInData = le64(data, 40), dataStart = input.position)
        }

        private inline fun objects(h: ByteArray, from: Int, to: Int, each: (ByteArray, Int, Int) -> Unit) {
            var at = from
            while (at + 24 <= to) {
                val size = le64(h, at + 16)
                if (size < 24 || at + size > to) break
                each(h.copyOfRange(at, at + 16), at + 24, (at + size).toInt())
                at += size.toInt()
            }
        }

        private class Builder {
            var packetSize = 0
            var totalPackets = 0L
            var prerollMs = 0L
            var playDuration100ns = 0L
            var stream: IntArray? = null
            var extra = ByteArray(0)
            var spread = intArrayOf(0, 0, 0)
            val gains = ArrayList<Metadata.Entry>()

            fun child(h: ByteArray, id: ByteArray, at: Int, end: Int) {
                when {
                    id.contentEquals(FILE_PROPERTIES) && end - at >= 80 -> {
                        totalPackets = le64(h, at + 32)
                        playDuration100ns = le64(h, at + 40)
                        prerollMs = le64(h, at + 56)
                        val min = le32(h, at + 68)
                        val max = le32(h, at + 72)
                        if (min != max || min !in MIN_PACKET..MAX_PACKET) throw malformed("packet size $min..$max")
                        packetSize = min.toInt()
                    }
                    id.contentEquals(STREAM_PROPERTIES) -> if (stream == null) streamProperties(h, at, end)
                    id.contentEquals(HEADER_EXTENSION) && end - at >= 22 -> objects(h, at + 22, end) { cid, cat, cend ->
                        if (cid.contentEquals(EXTENDED_STREAM_PROPERTIES)) embeddedStream(h, cat, cend)
                    }
                    id.contentEquals(EXTENDED_CONTENT) -> extendedContent(h, at, end)
                }
            }

            private fun embeddedStream(h: ByteArray, at: Int, end: Int) {
                if (end - at < 64) return
                val nameCount = le16(h, at + 60)
                val payloadCount = le16(h, at + 62)
                var p = at + 64
                repeat(nameCount) { if (p + 4 > end) return; p += 4 + le16(h, p + 2) }
                repeat(payloadCount) { if (p + 22 > end) return; p += 22 + le32(h, p + 18).toInt() }
                if (p + 24 <= end && h.copyOfRange(p, p + 16).contentEquals(STREAM_PROPERTIES) && stream == null) {
                    val size = le64(h, p + 16)
                    if (p + size <= end) streamProperties(h, p + 24, (p + size).toInt())
                }
            }

            private fun streamProperties(h: ByteArray, at: Int, end: Int) {
                if (end - at < 54 || !h.copyOfRange(at, at + 16).contentEquals(AUDIO)) return
                val typeLen = le32(h, at + 40).toInt()
                val ecLen = le32(h, at + 44).toInt()
                val number = le16(h, at + 48) and 0x7F
                val ts = at + 54
                if (typeLen < 16 || ts + typeLen + ecLen > end) return
                val tag = le16(h, ts)
                if (mimeFor(tag) == null) return
                val cb = if (typeLen >= 18) le16(h, ts + 16) else 0
                extra = h.copyOfRange(ts + 18, ts + 18 + cb.coerceAtMost(typeLen - 18).coerceAtLeast(0))
                stream = intArrayOf(number, tag, le16(h, ts + 2), le32(h, ts + 4).toInt(), (le32(h, ts + 8) * 8).toInt(), le16(h, ts + 12), le16(h, ts + 14))
                val ec = ts + typeLen
                if (h.copyOfRange(at + 16, at + 32).contentEquals(AUDIO_SPREAD) && ecLen >= 5) {
                    val span = h[ec].toInt() and 0xFF
                    val pkt = le16(h, ec + 1)
                    val chunk = le16(h, ec + 3)
                    spread = if (span > 1 && chunk > 0 && pkt / chunk > 1 && pkt % chunk == 0) intArrayOf(span, pkt, chunk) else intArrayOf(0, 0, 0)
                }
            }

            private fun extendedContent(h: ByteArray, at: Int, end: Int) {
                if (end - at < 2) return
                var p = at + 2
                repeat(le16(h, at)) {
                    if (p + 2 > end) return
                    val nameLen = le16(h, p)
                    if (p + 2 + nameLen + 4 > end) return
                    val name = utf16(h, p + 2, nameLen)
                    p += 2 + nameLen
                    val type = le16(h, p)
                    val valueLen = le16(h, p + 2)
                    p += 4
                    if (p + valueLen > end) return
                    if (type == 0 && (name.startsWith("REPLAYGAIN_", ignoreCase = true) || name.startsWith("R128_", ignoreCase = true))) {
                        gains += androidx.media3.extractor.metadata.vorbis.VorbisComment(name.uppercase(), utf16(h, p, valueLen))
                    }
                    p += valueLen
                }
            }

            fun build(totalPacketsInData: Long, dataStart: Long): AsfInfo {
                val s = stream ?: throw malformed("no WMA stream")
                if (packetSize <= 0) throw malformed("no file properties")
                if (s[2] !in 1..8 || s[3] !in 1..768_000) throw malformed("format ${s[2]} ch ${s[3]} Hz")
                val packets = if (totalPacketsInData > 0) totalPacketsInData else totalPackets
                val duration = (playDuration100ns / 10 - prerollMs * 1000).coerceAtLeast(0)
                return AsfInfo(
                    s[0], s[1], s[2], s[3], s[4], s[5], s[6], extra, packetSize, packets, dataStart, prerollMs, duration,
                    spread[0], spread[1], spread[2], if (gains.isEmpty()) null else Metadata(gains),
                )
            }
        }

        private fun utf16(b: ByteArray, at: Int, len: Int) = String(b, at, len, Charsets.UTF_16LE).trimEnd('\u0000')
        private fun malformed(why: String) = ParserException.createForMalformedContainer("ASF: $why", null)
        fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        fun le32(b: ByteArray, at: Int): Long = (le16(b, at).toLong()) or (le16(b, at + 2).toLong() shl 16)
        fun le64(b: ByteArray, at: Int): Long = le32(b, at) or (le32(b, at + 4) shl 32)
    }
}

/** ASF data packets (ASF spec §5.2): error correction, payload parsing information, single, multiple and compressed payloads. */
object AsfPackets {
    fun interface Payload {
        /** A piece of media object [objectNumber] of [stream]: [len] bytes of [data] from [from], at [offset] of an object of [objectSize]. */
        fun on(stream: Int, objectNumber: Int, offset: Int, objectSize: Int, timeMs: Long, data: ByteArray, from: Int, len: Int)
    }

    fun parse(p: ByteArray, packetSize: Int, out: Payload) {
        var at = 0
        var flags = p[at++].toInt() and 0xFF
        if (flags and 0x80 != 0) {
            at += flags and 0x0F
            if (at >= packetSize) return
            flags = p[at++].toInt() and 0xFF
        }
        val multiple = flags and 1 != 0
        val sequenceType = (flags shr 1) and 3
        val paddingType = (flags shr 3) and 3
        val packetLengthType = (flags shr 5) and 3
        val props = p[at++].toInt() and 0xFF
        val replicatedType = props and 3
        val offsetType = (props shr 2) and 3
        val objectType = (props shr 4) and 3
        val streamType = (props shr 6) and 3
        fun value(type: Int): Long {
            val v = when (type) {
                1 -> p[at].toLong() and 0xFF
                2 -> AsfInfo.le16(p, at).toLong()
                3 -> AsfInfo.le32(p, at)
                else -> 0L
            }
            at += when (type) { 1 -> 1; 2 -> 2; 3 -> 4; else -> 0 }
            return v
        }
        val packetLength = value(packetLengthType).toInt().let { if (packetLengthType == 0 || it <= 0 || it > packetSize) packetSize else it }
        value(sequenceType)
        val padding = value(paddingType).toInt()
        at += 6
        var count = 1
        var lengthType = 2
        if (multiple) {
            val pf = p[at++].toInt() and 0xFF
            count = pf and 0x3F
            lengthType = (pf shr 6) and 3
        }
        val end = (packetLength - padding).coerceIn(0, packetSize)
        repeat(count) {
            if (at >= end) return
            val stream = p[at++].toInt() and 0x7F
            val objectNumber = value(objectType).toInt()
            val offset = value(offsetType)
            val replicated = value(replicatedType).toInt()
            if (replicated < 0 || at + replicated > end) return
            var objectSize = 0
            var timeMs = 0L
            val compressed = replicated == 1
            var delta = 0
            if (compressed) {
                delta = p[at].toInt() and 0xFF
            } else if (replicated >= 8) {
                objectSize = AsfInfo.le32(p, at).toInt()
                timeMs = AsfInfo.le32(p, at + 4)
            }
            at += replicated
            val length = if (multiple) value(lengthType).toInt() else end - at
            if (length < 0 || at + length > end) return
            if (compressed) {
                var q = at
                var k = 0
                while (q < at + length) {
                    val sub = p[q++].toInt() and 0xFF
                    if (q + sub > at + length) break
                    out.on(stream, objectNumber + k, 0, sub, offset + k.toLong() * delta, p, q, sub)
                    q += sub
                    k++
                }
            } else if (objectSize > 0) {
                out.on(stream, objectNumber, offset.toInt(), objectSize, timeMs, p, at, length)
            }
            at += length
        }
    }
}

/** Puts media objects back together from their payloads; a piece that does not continue the object in progress drops it. */
class AsfAssembler {
    private companion object {
        /** A WMA media object is a few packets at most; a size claimed past this is a damaged payload header. */
        const val MAX_OBJECT = 8 shl 20
    }

    private var number = -1
    private var buffer = ByteArray(0)
    private var filled = 0
    private var timeMs = 0L

    fun reset() {
        number = -1
        filled = 0
    }

    fun add(objectNumber: Int, offset: Int, size: Int, time: Long, data: ByteArray, from: Int, len: Int, emit: (Long, ByteArray) -> Unit) {
        if (size !in 1..MAX_OBJECT) {
            reset()
            return
        }
        if (offset == 0) {
            number = objectNumber
            if (buffer.size < size) buffer = ByteArray(size)
            filled = 0
            timeMs = time
        } else if (objectNumber != number || offset != filled) {
            reset()
            return
        }
        if (size > buffer.size || len < 0 || filled + len > size) {
            reset()
            return
        }
        System.arraycopy(data, from, buffer, filled, len)
        filled += len
        if (filled == size) {
            emit(timeMs, buffer.copyOf(size))
            reset()
        }
    }
}
