#!/usr/bin/env bash
# Linux host integration test. Supply a clean checkout of the pinned FFmpeg revision.
set -euo pipefail
source_dir=$(realpath "${1:?FFmpeg source directory required}")
cd "$(dirname "$0")/.."
jni="$PWD/media3-ffmpeg/src/main/jni"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export LV_TAG_LIBRARY="$work/metadata.so" LV_TAG_SAMPLES="$work/samples"
mkdir "$LV_TAG_SAMPLES"
(
    cd "$work"
    mapfile -t formats < <(grep -Eo -- '--enable-(demuxer|parser)=[a-z0-9,]+' "$jni/build_ffmpeg.sh")
    "$source_dir/configure" --disable-x86asm --enable-pic --disable-programs --disable-everything \
        --disable-network --disable-avfilter --disable-avdevice --disable-doc --disable-swscale --disable-debug --disable-zlib --disable-bzlib --disable-lzma --disable-iconv \
        --enable-decoder=mp3,aac,ac3,eac3,dca,amrnb,amrwb,ape,wavpack,tak "${formats[@]}"
    make -j6
    g++ -std=c++17 -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I. -I"$source_dir" -fPIC -shared \
        "$jni/lossless.cc" libavformat/libavformat.a libavcodec/libavcodec.a libswresample/libswresample.a \
        libavutil/libavutil.a -o "$LV_TAG_LIBRARY"
)
(
    cd "$LV_TAG_SAMPLES"
    ff=${FFMPEG:-ffmpeg}
    "$ff" -nostdin -loglevel error -f lavfi -i 'color=red:s=40x40' -frames:v 1 cover.jpg
    for spec in 'mp3 libmp3lame' 'mp2 mp2' 'm4a aac' 'm4b aac' 'aac aac' 'ogg libvorbis' \
        'wav pcm_s16le' 'flac flac' 'aiff pcm_s16be' 'w64 pcm_s16le' 'au pcm_s16be' 'wma wmav2' \
        'mka flac' 'weba libopus' 'ac3 ac3' 'eac3 eac3' 'dts dca' 'opus libopus' 'wv wavpack'; do
        read -r ext encoder <<<"$spec"
        extra=()
        mux=()
        case "$ext" in
            mp3|m4a|flac) extra=(-i cover.jpg -map 0:a -map 1:v -c:v copy -disposition:v attached_pic) ;;
            ogg) mux=(-q:a 10) ;;
            m4b) mux=(-f mp4) ;;
            weba) mux=(-f webm) ;;
            aiff) mux=(-write_id3v2 1) ;;
            mka) mux=(-attach cover.jpg -metadata:s:t mimetype=image/jpeg) ;;
        esac
        "$ff" -nostdin -loglevel error -f lavfi -i 'sine=frequency=440:sample_rate=48000:duration=40' \
            "${extra[@]}" -metadata title='夜曲' -metadata album=Range -metadata artist=BEYOND -metadata track=3/10 \
            -c:a "$encoder" -strict -2 "${mux[@]}" "sample.$ext"
    done
)
./gradlew :app:testDefaultDebugUnitTest --tests '*AudioTagProbeTest' --rerun
