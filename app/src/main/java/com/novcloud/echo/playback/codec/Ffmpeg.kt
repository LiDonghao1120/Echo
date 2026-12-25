package com.novcloud.echo.playback.codec

import androidx.media3.decoder.SimpleDecoderOutputBuffer
import com.novcloud.echo.data.OwnFormats
import java.nio.ByteBuffer

/**
 * Echo's own FFmpeg build (LGPL, decoders only: APE and the WMA family, arm64-v8a), loaded on first use. Without the
 * library (another ABI, the JVM tests) nothing claims these formats and they fail as unsupported, like before.
 */
object Ffmpeg {
    private val loaded: Boolean by lazy { runCatching { System.loadLibrary("echoffmpeg") }.isSuccess }

    val available: Boolean get() = loaded

    /** FFmpeg's decoder for a sample MIME type the APE and ASF extractors give, or null. */
    fun codecFor(mimeType: String?): String? = when (mimeType) {
        OwnFormats.MIME_APE -> "ape"
        AsfInfo.MIME_WMAV1 -> "wmav1"
        AsfInfo.MIME_WMAV2 -> "wmav2"
        AsfInfo.MIME_WMAPRO -> "wmapro"
        AsfInfo.MIME_WMALOSSLESS -> "wmalossless"
        else -> null
    }

    fun has(codec: String): Boolean = available && nativeHasDecoder(codec)

    fun version(): String = if (available) nativeVersion() else ""

    val inputPadding: Int get() = if (available) nativePadding() else 0

    external fun nativeVersion(): String
    external fun nativePadding(): Int
    external fun nativeHasDecoder(codec: String): Boolean
    external fun nativeOpen(
        codec: String, extraData: ByteArray?, outputFloat: Boolean, sampleRate: Int, channels: Int,
        blockAlign: Int, bitRate: Int, bitsPerSample: Int,
    ): Long
    external fun nativeDecode(context: Long, input: ByteBuffer, inputSize: Int, owner: FfmpegDecoder, outputBuffer: SimpleDecoderOutputBuffer, output: ByteBuffer, outputSize: Int): Int
    external fun nativeChannels(context: Long): Int
    external fun nativeSampleRate(context: Long): Int
    external fun nativeFlush(context: Long)
    external fun nativeClose(context: Long)
}
