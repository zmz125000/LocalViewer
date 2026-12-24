# Media3 FFmpeg audio and video decoders

This module vendors the AndroidX Media3 FFmpeg decoder source from the
[`1.11.0` tag](https://github.com/androidx/media/tree/1.11.0/libraries/decoder_ffmpeg).
It is licensed under Apache 2.0. The native `libffmpegJNI.so` files are built
from [FFmpeg 9.1 commit `74e4393595cf2b5857f0da925c4e0dd74ea306e5`](https://github.com/FFmpeg/FFmpeg/commit/74e4393595cf2b5857f0da925c4e0dd74ea306e5)
using the enabled decoders in `build-native.sh`. FFmpeg is licensed separately
under LGPL 2.1 or later; its license text is in `LICENSE-FFMPEG-LGPL-2.1`.

To rebuild on Linux with the Android NDK installed:

```sh
git init /tmp/ffmpeg-9.1
git -C /tmp/ffmpeg-9.1 remote add origin https://github.com/FFmpeg/FFmpeg.git
git -C /tmp/ffmpeg-9.1 fetch --depth 1 origin 74e4393595cf2b5857f0da925c4e0dd74ea306e5
git -C /tmp/ffmpeg-9.1 checkout FETCH_HEAD
./media3-ffmpeg/build-native.sh /tmp/ffmpeg-9.1 /path/to/Android/Sdk/ndk/29.0.14206865
```

The local ExperimentalFfmpegVideoRenderer implements software decoding and
Surface output. Media3 tries platform video renderers first for ordinary AVC,
MPEG-2 and MPEG-4 Visual tracks. High 10 AVC is routed directly to FFmpeg
based on the codec string or SPS. MP4 and Matroska keep their Media3 extractors.

LegacyVideoExtractor recognizes ASF/WMV, AVI, RealMedia, MPEG program streams (including
unencrypted VOB), FLV and Ogg by signature. It passes compressed packets to
Media3 and uses the player data source for sequential reads and index probes.
These containers use software video decoding, including VC-1, WMV, MPEG-1/2,
MPEG-4 Visual, Motion JPEG, FLV1, RV10–RV40 and Theora.
Audio includes Cook, WMA, MP2, AC-3 and DVD LPCM.
The legacy extractor publishes audio and video tracks only. External subtitles
still use Media3. DVD menus, encrypted discs and embedded DVD subtitles are
outside its scope. Software output is 8-bit RGBA, including for High 10 AVC.
The decoder limits frames to 4096 × 2304 pixels in total.

The music player also uses a small libavformat build for standalone WavPack
(.wv), Monkey's Audio (.ape) and TAK (.tak) files. FFmpeg network access is disabled. The app
provides seekable input through LosslessSource and exposes decoded PCM to
Media3 as WAV or RF64. The input must declare a sample count. Hybrid WavPack
correction files (.wvc) are not loaded.

AudioTagProbe uses the demuxers listed in src/main/jni/build_ffmpeg.sh for
metadata and artwork through a bounded, seekable input. It reads container
headers first. When timing is missing it samples up to another 128 KiB for
stream parameters, within a total limit of 12 MiB and 192 read callbacks.
Durations derived from the sampled bitrate are estimates.

Run `./media3-ffmpeg/test-metadata.sh /path/to/clean/FFmpeg` on Linux to build
the host JNI probe and generate temporary tagged fixtures. Set `JAVA_HOME`
to the JDK and `FFMPEG` to an FFmpeg executable with libmp3lame, libvorbis
and libopus enabled. The script uses the configured Android SDK for Gradle.

For thumbnails, the app keeps its MP4, Matroska and TS indexes. It sends
High 10 AVC keyframes directly to FFmpeg and retries AVC, MPEG-1/2, MPEG-4
Visual and H.263 keyframes when platform decoding fails. Other containers
and unrecognized tracks can use libavformat to find early video sync packets.
This probe uses at most 96 range callbacks and 6 MiB of input. Thumbnail
decoding runs separately from network fetching and scales to the cache size.

Run `./media3-ffmpeg/test-thumbnails.sh /path/to/clean/FFmpeg` on Linux with
the same JDK and SDK setup as the metadata test. The fixture generator also
needs libx264 with 10-bit encoding and libtheora. It checks decoded pixels
and range reads for legacy containers, WMV in MKV, and High 10 in MKV and MP4.
