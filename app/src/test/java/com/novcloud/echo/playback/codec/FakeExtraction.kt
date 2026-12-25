package com.novcloud.echo.playback.codec

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream

/** An in-memory file, read through Media3's own ExtractorInput, and an output that records what an extractor emits. */
class FakeExtraction(private val file: ByteArray, private val knownLength: Boolean = true) : ExtractorOutput, TrackOutput {
    data class Sample(val timeUs: Long, val flags: Int, val data: ByteArray)

    var format: Format? = null
    var seekMap: SeekMap? = null
    var durationUs = C.TIME_UNSET
    val samples = ArrayList<Sample>()
    private val pending = ByteArrayOutputStream()

    fun input(position: Long): ExtractorInput {
        val reader = object : DataReader {
            var at = position.toInt()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (at >= file.size) return C.RESULT_END_OF_INPUT
                val n = minOf(length, file.size - at)
                System.arraycopy(file, at, buffer, offset, n)
                at += n
                return n
            }
        }
        return DefaultExtractorInput(reader, position, if (knownLength) file.size.toLong() else C.LENGTH_UNSET.toLong())
    }

    /** Runs [extractor] from [from] until it ends or [maxSamples] samples are out, following its seeks. */
    fun run(extractor: Extractor, from: Long = 0, maxSamples: Int = Int.MAX_VALUE) {
        var input = input(from)
        val holder = PositionHolder()
        var guard = 0
        while (samples.size < maxSamples && guard++ < 100_000) {
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> input = input(holder.position)
            }
        }
    }

    override fun track(id: Int, type: Int): TrackOutput = this
    override fun endTracks() = Unit
    override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }

    override fun format(format: Format) { this.format = format }
    override fun durationUs(durationUs: Long) { this.durationUs = durationUs }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        val b = ByteArray(length)
        val n = input.read(b, 0, length)
        if (n == C.RESULT_END_OF_INPUT) return n
        pending.write(b, 0, n)
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        val b = ByteArray(length)
        data.readBytes(b, 0, length)
        pending.write(b)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val all = pending.toByteArray()
        check(size == all.size) { "sample size $size but ${all.size} bytes written" }
        samples += Sample(timeUs, flags, all)
        pending.reset()
    }
}

/** Little-endian file building for the synthetic APE and ASF files. */
class LeWriter {
    private val out = ByteArrayOutputStream()
    val size get() = out.size()
    fun u8(v: Int) = apply { out.write(v and 0xFF) }
    fun u16(v: Int) = apply { u8(v); u8(v shr 8) }
    fun u32(v: Long) = apply { u16((v and 0xFFFF).toInt()); u16(((v shr 16) and 0xFFFF).toInt()) }
    fun u64(v: Long) = apply { u32(v and 0xFFFFFFFFL); u32(v ushr 32) }
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun ascii(s: String) = bytes(s.toByteArray(Charsets.ISO_8859_1))
    fun zeros(n: Int) = bytes(ByteArray(n))
    fun toByteArray(): ByteArray = out.toByteArray()
}

fun pattern(n: Int, seed: Int) = ByteArray(n) { ((it * 31 + seed * 17) and 0xFF).toByte() }
