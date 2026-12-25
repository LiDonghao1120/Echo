package com.novcloud.echo.playback.codec

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.nio.ByteBuffer

/**
 * One FFmpeg decoder for a stream. After a seek the frame holding the target usually starts before it (an APE frame is
 * several seconds long), so the samples before the target are cut from that frame's output instead of being played.
 */
class FfmpegDecoder(format: Format, inputBuffers: Int, outputBuffers: Int, outputFloat: Boolean) :
    SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException>(arrayOfNulls(inputBuffers), arrayOfNulls(outputBuffers)) {

    private val codec = requireNotNull(Ffmpeg.codecFor(format.sampleMimeType))
    private var context: Long
    private var outputSize = if (outputFloat) INITIAL_OUTPUT * 2 else INITIAL_OUTPUT
    val encoding: Int = if (outputFloat) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
    @Volatile var channels = format.channelCount
        private set
    @Volatile var sampleRate = format.sampleRate
        private set

    init {
        if (!Ffmpeg.available) throw FfmpegDecoderException("FFmpeg library not loaded")
        val params = CodecParams.from(format.initializationData.getOrNull(1))
        context = Ffmpeg.nativeOpen(
            codec, format.initializationData.getOrNull(0)?.takeIf { it.isNotEmpty() }, outputFloat, format.sampleRate, format.channelCount,
            params.blockAlign, params.bitRate, params.bitsPerSample,
        )
        if (context == 0L) throw FfmpegDecoderException("could not open $codec")
        setInitialInputBufferSize(if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else DEFAULT_INPUT)
    }

    override fun getName() = "echo-ffmpeg-${Ffmpeg.version()}-$codec"

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT, Ffmpeg.inputPadding)

    override fun createOutputBuffer() = SimpleDecoderOutputBuffer(::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable) = FfmpegDecoderException("unexpected decode error", error)

    override fun decode(input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean): FfmpegDecoderException? {
        if (reset) Ffmpeg.nativeFlush(context)
        val data = input.data ?: return null
        val skipped = output.shouldBeSkipped
        var out = output.init(input.timeUs, outputSize)
        val result = Ffmpeg.nativeDecode(context, data, data.limit(), this, output, out, outputSize)
        when {
            result == ERROR_OTHER -> return FfmpegDecoderException("decode error in $codec")
            result <= 0 -> {
                output.shouldBeSkipped = true
                return null
            }
        }
        channels = Ffmpeg.nativeChannels(context)
        sampleRate = Ffmpeg.nativeSampleRate(context)
        out = requireNotNull(output.data)
        out.position(0)
        out.limit(result)
        if (skipped) trimToStart(input.timeUs, output, out, result)
        return null
    }

    /** Keeps the part of a frame that starts before the output start time but runs past it. */
    private fun trimToStart(timeUs: Long, output: SimpleDecoderOutputBuffer, out: ByteBuffer, bytes: Int) {
        val frameBytes = channels * if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        if (frameBytes <= 0 || sampleRate <= 0) return
        val frames = bytes / frameBytes
        fun at(frame: Int) = timeUs + frame.toLong() * C.MICROS_PER_SECOND / sampleRate
        if (frames == 0 || !isAtLeastOutputStartTimeUs(at(frames))) return
        val first = SeekTrim.firstFrameAtOrAfterStart(frames) { isAtLeastOutputStartTimeUs(at(it)) }
        if (first >= frames) return
        out.position(first * frameBytes)
        output.timeUs = at(first)
        output.shouldBeSkipped = false
    }

    @Suppress("unused")
    fun growOutputBuffer(output: SimpleDecoderOutputBuffer, required: Int): ByteBuffer {
        outputSize = required
        return output.grow(required)
    }

    override fun release() {
        super.release()
        Ffmpeg.nativeClose(context)
        context = 0
    }

    private companion object {
        const val INITIAL_OUTPUT = 65_536
        const val DEFAULT_INPUT = 16_384
        const val ERROR_OTHER = -2
    }
}

/** Where a frame's output should start after a seek, found by bisection over the decoder's own start-time check. */
object SeekTrim {
    /** The first of [frames] for which [atOrAfterStart] holds (it holds for every frame after it), or [frames]. */
    fun firstFrameAtOrAfterStart(frames: Int, atOrAfterStart: (Int) -> Boolean): Int {
        var lo = 0
        var hi = frames
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (atOrAfterStart(mid)) hi = mid else lo = mid + 1
        }
        return lo
    }
}

class FfmpegDecoderException(message: String, cause: Throwable? = null) : androidx.media3.decoder.DecoderException(message, cause)
