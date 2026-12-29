#!/usr/bin/env bash
set -euo pipefail

# Build Media3 1.11.0's FFmpeg JNI wrapper against FFmpeg 9.1.
# Usage: ./media3-ffmpeg/build-native.sh /path/to/FFmpeg /path/to/android-ndk
module_dir="$(cd "$(dirname "$0")" && pwd)"
ffmpeg_source="$(realpath "${1:?FFmpeg source directory required}")"
ndk_dir="$(realpath "${2:?Android NDK directory required}")"
jni_dir="$module_dir/src/main/jni"
ffmpeg_link="$jni_dir/ffmpeg"
expected_commit=74e4393595cf2b5857f0da925c4e0dd74ea306e5

if [[ "$(git -C "$ffmpeg_source" rev-parse HEAD)" != "$expected_commit" ]]; then
    echo "Expected FFmpeg 9.1 commit $expected_commit" >&2
    exit 1
fi
if [[ -e "$ffmpeg_link" || -L "$ffmpeg_link" ]]; then
    echo "$ffmpeg_link already exists" >&2
    exit 1
fi
ln -s "$ffmpeg_source" "$ffmpeg_link"
trap 'rm -f "$ffmpeg_link"' EXIT

bash "$jni_dir/build_ffmpeg.sh" "$module_dir/src/main" "$ndk_dir" linux-x86_64 31 \
    vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd wavpack ape tak h264 mjpeg mjpegb dvvideo mpeg1video mpeg2video mpeg4 msmpeg4v1 msmpeg4v2 msmpeg4v3 wmv1 wmv2 wmv3 vc1 flv vp6f rv10 rv20 rv30 rv40 cook theora wmav1 wmav2 wmapro wmalossless mp2 pcm_dvd pcm_dvda pcm_bluray pcm_s16le

for abi in arm64-v8a armeabi-v7a x86_64; do
    build_dir="$module_dir/build/native/$abi"
    cmake -S "$jni_dir" -B "$build_dir" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$ndk_dir/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-31 \
        -DCMAKE_BUILD_TYPE=Release
    cmake --build "$build_dir"
    mkdir -p "$module_dir/src/main/jniLibs/$abi"
    cp "$build_dir/libffmpegJNI.so" "$module_dir/src/main/jniLibs/$abi/"
    "$ndk_dir/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-debug \
        "$module_dir/src/main/jniLibs/$abi/libffmpegJNI.so"
done
