#!/usr/bin/env bash
# Builds libechoffmpeg.so for arm64-v8a: FFmpeg's APE and WMA decoders (LGPL 2.1+, no GPL parts) and Echo's JNI bridge.
# Needs an Android NDK (ANDROID_NDK_HOME, ANDROID_NDK_LATEST_HOME or the newest under $ANDROID_HOME/ndk) on linux-x86_64,
# plus make. Output: ffmpeg/out/jniLibs/arm64-v8a/libechoffmpeg.so, picked up by the app's build.
set -euo pipefail

FFMPEG_VERSION=7.1.1
FFMPEG_SHA256=733984395e0dbbe5c046abda2dc49a5544e7e0e1e2366bba849222ae9e3a03b1
API=26
DECODERS=(ape wmav1 wmav2 wmapro wmalossless)

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$HERE/work"
OUT="$HERE/out/jniLibs/arm64-v8a"

find_ndk() {
  for d in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_LATEST_HOME:-}" $(ls -1d "${ANDROID_HOME:-/nonexistent}"/ndk/*/ 2>/dev/null | sort -V -r); do
    [ -n "$d" ] && [ -x "$d/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" ] && { echo "${d%/}"; return; }
  done
  return 1
}
NDK="$(find_ndk)" || { echo "No Android NDK with a linux-x86_64 toolchain found" >&2; exit 1; }
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$BIN/aarch64-linux-android${API}-clang"
echo "NDK: $NDK"

mkdir -p "$WORK" "$OUT"
TARBALL="$WORK/ffmpeg-$FFMPEG_VERSION.tar.xz"
if [ ! -f "$TARBALL" ] || ! echo "$FFMPEG_SHA256  $TARBALL" | sha256sum -c --status; then
  curl -fsSL --retry 5 --retry-delay 5 -o "$TARBALL" "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz"
  echo "$FFMPEG_SHA256  $TARBALL" | sha256sum -c
fi
SRC="$WORK/ffmpeg-$FFMPEG_VERSION"
rm -rf "$SRC" && tar -xJf "$TARBALL" -C "$WORK"

cd "$SRC"
ENABLE=()
for d in "${DECODERS[@]}"; do ENABLE+=("--enable-decoder=$d"); done
./configure \
  --prefix="$WORK/install" \
  --target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile \
  --cc="$CC" --cxx="$BIN/aarch64-linux-android${API}-clang++" \
  --nm="$BIN/llvm-nm" --ar="$BIN/llvm-ar" --ranlib="$BIN/llvm-ranlib" --strip="$BIN/llvm-strip" \
  --enable-static --disable-shared --enable-pic --enable-small \
  --disable-autodetect --disable-programs --disable-doc --disable-everything \
  --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter --disable-network \
  --disable-symver --disable-vulkan --disable-v4l2-m2m \
  --enable-avcodec --enable-avutil --enable-swresample \
  --extra-cflags="-fPIC -fvisibility=hidden" \
  "${ENABLE[@]}"
grep -q "^CONFIG_GPL=no\|^!CONFIG_GPL=yes" ffbuild/config.mak || grep -q "CONFIG_GPL 0" config.h
make -j"$(nproc)"
make install-libs install-headers

"$CC" -shared -fPIC -O2 -fvisibility=hidden \
  -I"$WORK/install/include" "$HERE/echo_ffmpeg_jni.c" \
  "$WORK/install/lib/libavcodec.a" "$WORK/install/lib/libswresample.a" "$WORK/install/lib/libavutil.a" \
  -lm -llog -Wl,-Bsymbolic -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 \
  -o "$OUT/libechoffmpeg.so"
"$BIN/llvm-strip" --strip-unneeded "$OUT/libechoffmpeg.so"
ls -la "$OUT/libechoffmpeg.so"
"$BIN/llvm-nm" -D --defined-only "$OUT/libechoffmpeg.so" | grep -c "Java_com_novcloud_echo_playback_codec_Ffmpeg_"
