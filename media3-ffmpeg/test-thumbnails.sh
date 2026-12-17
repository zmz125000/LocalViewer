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
        --enable-decoder=rv10,rv20,rv30,rv40,h264,mjpeg,mjpegb,dvvideo,wmv2,flv,theora,mpeg1video,mpeg2video,mpeg4,mp2,ac3 "${formats[@]}"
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
fixture ts mpeg2video mp2 -f mpegts
"${FFMPEG:-ffmpeg}" -nostdin -loglevel error -f lavfi -i testsrc2=size=720x576:rate=25 \
    -t 1 -vf setsar=16/15 -c:v dvvideo -threads:v 1 -pix_fmt yuv420p "$LV_THUMB_SAMPLES/test.dv.mov"
fixture rm rv10 ac3
fixture wmv wmv2 wmav2
fixture avi mpeg4 mp3
"${FFMPEG:-ffmpeg}" -nostdin -loglevel error -f lavfi -i testsrc2=size=160x120:rate=30 \
    -f lavfi -i sine=frequency=440:sample_rate=44100 -t 427 -c:v mpeg4 -vtag DIVX \
    -enc_time_base:v 1:1000 -fps_mode passthrough -c:a libmp3lame "$LV_THUMB_SAMPLES/test.sparse.avi"
fixture mjpg.avi mjpeg pcm_s16le -threads:v 1
fixture mov libx264 aac -profile:v baseline -level:v 3.0
# Reproduce a High@1.3 container header around a Baseline@3 AVC stream.
python3 - "$LV_THUMB_SAMPLES/test.mov" <<'PYTHON'
from pathlib import Path
import sys
path = Path(sys.argv[1])
data = bytearray(path.read_bytes())
offset = data.index(b"avcC") + 5
data[offset:offset+3] = bytes([100, 0, 13])
path.write_bytes(data)
PYTHON
fixture vob mpeg2video ac3 -f vob -bf 2
fixture mpg mpeg1video mp2
fixture ogv libtheora libvorbis
fixture flv flv mp3 -ar 44100
fixture mixed.mkv wmv2 wmav2
fixture mkv libx264 aac -pix_fmt yuv420p10le -profile:v high10
fixture mp4 libx264 aac -pix_fmt yuv420p10le -profile:v high10
./gradlew :app:testDefaultDebugUnitTest --tests '*FfmpegThumbnailTest' --rerun
