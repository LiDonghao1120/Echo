/*
 * Echo's JNI bridge to FFmpeg's audio decoders.
 *
 * Adapted from AndroidX Media3's decoder_ffmpeg/src/main/jni/ffmpeg_jni.cc (1.8.0),
 * Copyright (C) 2016 The Android Open Source Project, licensed under the Apache License, Version 2.0
 * (http://www.apache.org/licenses/LICENSE-2.0). Changes: rewritten in C for Echo's classes, audio only, and the codec
 * context also takes sample rate, channel count, block align, bit rate and bits per coded sample (needed by the APE and
 * WMA decoders, which get no container from FFmpeg here).
 */
#include <android/log.h>
#include <jni.h>
#include <stdlib.h>
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>

#define LOG_TAG "echo_ffmpeg"
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

#define FN(RET, NAME, ...) JNIEXPORT RET JNICALL Java_com_novcloud_echo_playback_codec_Ffmpeg_##NAME(JNIEnv *env, jobject thiz, ##__VA_ARGS__)

static const int ERROR_INVALID_DATA = -1;
static const int ERROR_OTHER = -2;

static jmethodID growOutputBuffer;

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
  JNIEnv *env;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return -1;
  jclass decoder = (*env)->FindClass(env, "com/novcloud/echo/playback/codec/FfmpegDecoder");
  if (!decoder) return -1;
  growOutputBuffer = (*env)->GetMethodID(env, decoder, "growOutputBuffer",
                                         "(Landroidx/media3/decoder/SimpleDecoderOutputBuffer;I)Ljava/nio/ByteBuffer;");
  if (!growOutputBuffer) return -1;
  return JNI_VERSION_1_6;
}

static void logError(const char *where, int error) {
  char buffer[256];
  av_strerror(error, buffer, sizeof(buffer));
  LOGE("%s failed: %d %s", where, error, buffer);
}

static void closeContext(AVCodecContext *context) {
  if (!context) return;
  SwrContext *swr = (SwrContext *)context->opaque;
  if (swr) swr_free(&swr);
  context->opaque = NULL;
  avcodec_free_context(&context);
}

FN(jstring, nativeVersion) { return (*env)->NewStringUTF(env, LIBAVCODEC_IDENT); }

FN(jint, nativePadding) { return (jint)AV_INPUT_BUFFER_PADDING_SIZE; }

static const AVCodec *codecByName(JNIEnv *env, jstring name) {
  if (!name) return NULL;
  const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
  const AVCodec *codec = avcodec_find_decoder_by_name(chars);
  (*env)->ReleaseStringUTFChars(env, name, chars);
  return codec;
}

FN(jboolean, nativeHasDecoder, jstring name) { return codecByName(env, name) != NULL; }

FN(jlong, nativeOpen, jstring name, jbyteArray extraData, jboolean outputFloat, jint sampleRate, jint channels,
   jint blockAlign, jint bitRate, jint bitsPerSample) {
  const AVCodec *codec = codecByName(env, name);
  if (!codec) {
    LOGE("no decoder");
    return 0;
  }
  AVCodecContext *context = avcodec_alloc_context3(codec);
  if (!context) return 0;
  context->request_sample_fmt = outputFloat ? AV_SAMPLE_FMT_FLT : AV_SAMPLE_FMT_S16;
  if (extraData) {
    jsize size = (*env)->GetArrayLength(env, extraData);
    context->extradata = (uint8_t *)av_mallocz(size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!context->extradata) {
      closeContext(context);
      return 0;
    }
    context->extradata_size = size;
    (*env)->GetByteArrayRegion(env, extraData, 0, size, (jbyte *)context->extradata);
  }
  if (sampleRate > 0) context->sample_rate = sampleRate;
  if (channels > 0) av_channel_layout_default(&context->ch_layout, channels);
  if (blockAlign > 0) context->block_align = blockAlign;
  if (bitRate > 0) context->bit_rate = bitRate;
  if (bitsPerSample > 0) context->bits_per_coded_sample = bitsPerSample;
  context->err_recognition = AV_EF_IGNORE_ERR;
  int result = avcodec_open2(context, codec, NULL);
  if (result < 0) {
    logError("avcodec_open2", result);
    closeContext(context);
    return 0;
  }
  return (jlong)(intptr_t)context;
}

static int transformError(int error) { return error == AVERROR_INVALIDDATA ? ERROR_INVALID_DATA : ERROR_OTHER; }

FN(jint, nativeDecode, jlong jcontext, jobject inputData, jint inputSize, jobject owner, jobject outputBuffer,
   jobject outputData, jint outputSize) {
  AVCodecContext *context = (AVCodecContext *)(intptr_t)jcontext;
  if (!context || !inputData || !outputData || inputSize < 0 || outputSize < 0) return ERROR_OTHER;
  uint8_t *input = (uint8_t *)(*env)->GetDirectBufferAddress(env, inputData);
  uint8_t *output = (uint8_t *)(*env)->GetDirectBufferAddress(env, outputData);
  AVPacket *packet = av_packet_alloc();
  if (!packet) return ERROR_OTHER;
  packet->data = input;
  packet->size = inputSize;
  int result = avcodec_send_packet(context, packet);
  av_packet_free(&packet);
  if (result) {
    logError("avcodec_send_packet", result);
    return transformError(result);
  }
  int written = 0;
  AVFrame *frame = av_frame_alloc();
  if (!frame) return ERROR_OTHER;
  while (1) {
    result = avcodec_receive_frame(context, frame);
    if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) break;
    if (result) {
      logError("avcodec_receive_frame", result);
      av_frame_free(&frame);
      return transformError(result);
    }
    int channelCount = context->ch_layout.nb_channels;
    SwrContext *swr = (SwrContext *)context->opaque;
    if (!swr) {
      result = swr_alloc_set_opts2(&swr, &context->ch_layout, context->request_sample_fmt, context->sample_rate,
                                   &context->ch_layout, context->sample_fmt, context->sample_rate, 0, NULL);
      if (result < 0 || (result = swr_init(swr)) < 0) {
        logError("swr_init", result);
        if (swr) swr_free(&swr);
        av_frame_free(&frame);
        return transformError(result);
      }
      context->opaque = swr;
    }
    int outSamples = swr_get_out_samples(swr, frame->nb_samples);
    int bytesPerSample = av_get_bytes_per_sample(context->request_sample_fmt);
    int needed = written + outSamples * channelCount * bytesPerSample;
    if (needed > outputSize) {
      jobject grown = (*env)->CallObjectMethod(env, owner, growOutputBuffer, outputBuffer, needed);
      if ((*env)->ExceptionCheck(env) || !grown) {
        LOGE("growOutputBuffer failed");
        av_frame_free(&frame);
        return ERROR_OTHER;
      }
      output = (uint8_t *)(*env)->GetDirectBufferAddress(env, grown);
      outputSize = needed;
    }
    uint8_t *out = output + written;
    result = swr_convert(swr, &out, outSamples, (const uint8_t **)frame->data, frame->nb_samples);
    av_frame_unref(frame);
    if (result < 0) {
      logError("swr_convert", result);
      av_frame_free(&frame);
      return transformError(result);
    }
    written += result * channelCount * bytesPerSample;
  }
  av_frame_free(&frame);
  return written;
}

FN(jint, nativeChannels, jlong jcontext) {
  AVCodecContext *context = (AVCodecContext *)(intptr_t)jcontext;
  return context ? context->ch_layout.nb_channels : 0;
}

FN(jint, nativeSampleRate, jlong jcontext) {
  AVCodecContext *context = (AVCodecContext *)(intptr_t)jcontext;
  return context ? context->sample_rate : 0;
}

FN(void, nativeFlush, jlong jcontext) {
  AVCodecContext *context = (AVCodecContext *)(intptr_t)jcontext;
  if (context) avcodec_flush_buffers(context);
}

FN(void, nativeClose, jlong jcontext) { closeContext((AVCodecContext *)(intptr_t)jcontext); }
