package com.novcloud.echo.playback.codec

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer

/**
 * Plays the formats only Echo's FFmpeg build decodes (APE, WMA) into the same audio sink as the other renderers, so
 * ReplayGain, effects, fades and the crossfade apply to them unchanged. Every other format is left to MediaCodec.
 */
class OwnAudioRenderer(handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink) :
    DecoderAudioRenderer<FfmpegDecoder>(handler, listener, sink) {

    override fun getName() = "EchoFfmpegAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        val codec = Ffmpeg.codecFor(format.sampleMimeType) ?: return C.FORMAT_UNSUPPORTED_TYPE
        if (!Ffmpeg.has(codec)) return C.FORMAT_UNSUPPORTED_SUBTYPE
        if (!sinkSupportsFormat(Util.getPcmFormat(C.ENCODING_PCM_16BIT, format.channelCount, format.sampleRate))) return C.FORMAT_UNSUPPORTED_SUBTYPE
        return if (format.cryptoType != C.CRYPTO_TYPE_NONE) C.FORMAT_UNSUPPORTED_DRM else C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) =
        FfmpegDecoder(format, BUFFERS, BUFFERS, outputFloat = sinkSupportsFormat(Util.getPcmFormat(C.ENCODING_PCM_FLOAT, format.channelCount, format.sampleRate)))

    override fun getOutputFormat(decoder: FfmpegDecoder): Format = Util.getPcmFormat(decoder.encoding, decoder.channels, decoder.sampleRate)

    private companion object {
        const val BUFFERS = 16
    }
}
