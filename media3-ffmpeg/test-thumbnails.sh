#!/usr/bin/env bash
# Run against a clean checkout of the pinned FFmpeg revision on Linux.
set -euo pipefail
source_dir=$(realpath "${1:?FFmpeg source directory required}")
cd "$(dirname "$0")/.."
jni="$PWD/media3-ffmpeg/src/main/jni"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export LV_THUMB_LIBRARY="$work/thumb.so" LV_THUMB_SAMPLES="$work/samples"
mkdir "$LV_THUMB_SAMPLES"
(
    cd "$work"
    mapfile -t formats < <(grep -Eo -- '--enable-(demuxer|parser)=[a-z0-9,]+' "$jni/build_ffmpeg.sh")
    "$source_dir/configure" --disable-x86asm --enable-pic --disable-programs --disable-everything \
        --disable-network --disable-avfilter --disable-avdevice --disable-doc --disable-debug \
        --disable-zlib --disable-bzlib --disable-lzma --disable-iconv \
        --enable-decoder=h264,wmv2,flv,theora,mpeg1video,mpeg2video,mpeg4,mp2,ac3 "${formats[@]}"
    make -j6
    g++ -std=c++17 -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I. -I"$source_dir" -fPIC -shared \
        "$jni/video.cc" "$jni/legacy.cc" libavformat/libavformat.a libavcodec/libavcodec.a \
        libswscale/libswscale.a libswresample/libswresample.a libavutil/libavutil.a \
        -Wl,-Bsymbolic,--no-undefined -o "$LV_THUMB_LIBRARY"
)
fixture() {
    "${FFMPEG:-ffmpeg}" -nostdin -loglevel error -f lavfi -i testsrc2=size=320x240:rate=25 \
        -f lavfi -i sine=frequency=440:sample_rate=48000 -vf 'drawbox=color=black:t=fill:enable=lt(t\,6)' -t 25 -g 25 -c:v "$2" -c:a "$3" \
        "${@:4}" "$LV_THUMB_SAMPLES/test.$1"
}
fixture wmv wmv2 wmav2
fixture avi mpeg4 mp3
fixture vob mpeg2video ac3 -f vob -bf 2
fixture mpg mpeg1video mp2
fixture ogv libtheora libvorbis
fixture flv flv mp3 -ar 44100
fixture mixed.mkv wmv2 wmav2
fixture mkv libx264 aac -pix_fmt yuv420p10le -profile:v high10
fixture mp4 libx264 aac -pix_fmt yuv420p10le -profile:v high10
./gradlew :app:testDefaultDebugUnitTest --tests '*FfmpegThumbnailTest' --rerun
