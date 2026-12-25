-keep class com.novcloud.echo.playback.PlaybackService { *; }
-dontwarn org.slf4j.**
# FFmpeg JNI (ffmpeg/echo_ffmpeg_jni.c) binds these by name.
-keepclasseswithmembernames,includedescriptorclasses class com.novcloud.echo.playback.codec.Ffmpeg { native <methods>; }
-keep class com.novcloud.echo.playback.codec.FfmpegDecoder { public java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int); }
-keep class androidx.media3.decoder.SimpleDecoderOutputBuffer
