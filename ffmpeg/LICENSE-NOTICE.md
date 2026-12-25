# FFmpeg in Echo

Echo's APK carries `libechoffmpeg.so` (arm64-v8a), built by `build.sh` in this folder:

- **FFmpeg 7.1.1** (https://ffmpeg.org), libavcodec, libavutil and libswresample with only the `ape`, `wmav1`, `wmav2`,
  `wmapro` and `wmalossless` decoders enabled. Configured without `--enable-gpl` or `--enable-nonfree`, so this build is
  licensed under the **GNU Lesser General Public License, version 2.1 or later**. Source:
  https://ffmpeg.org/releases/ffmpeg-7.1.1.tar.xz (sha256 in `build.sh`); the exact build is reproducible with `build.sh`.
  FFmpeg is a trademark of Fabrice Bellard.
- **echo_ffmpeg_jni.c**, adapted from AndroidX Media3's `ffmpeg_jni.cc` (Copyright 2016 The Android Open Source Project,
  Apache License 2.0).

The library is loaded at runtime from the APK and can be replaced with a build of a modified FFmpeg using `build.sh`.
