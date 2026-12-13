# Media3 FFmpeg audio decoder

This module vendors the AndroidX Media3 FFmpeg decoder source from the
[`1.11.0` tag](https://github.com/androidx/media/tree/1.11.0/libraries/decoder_ffmpeg).
It is licensed under Apache 2.0. The native `libffmpegJNI.so` files are built
from [FFmpeg commit `573f2b81ebd97da81def2ba762e81b0328547004`](https://github.com/FFmpeg/FFmpeg/commit/573f2b81ebd97da81def2ba762e81b0328547004)
using the enabled decoders in `build-native.sh`. FFmpeg is licensed separately
under LGPL 2.1 or later; its license text is in `LICENSE-FFMPEG-LGPL-2.1`.

To rebuild on Linux with the Android NDK installed:

```sh
git init /tmp/ffmpeg-6.0
git -C /tmp/ffmpeg-6.0 remote add origin https://github.com/FFmpeg/FFmpeg.git
git -C /tmp/ffmpeg-6.0 fetch --depth 1 origin 573f2b81ebd97da81def2ba762e81b0328547004
git -C /tmp/ffmpeg-6.0 checkout FETCH_HEAD
./media3-ffmpeg/build-native.sh /tmp/ffmpeg-6.0 /path/to/Android/Sdk/ndk/29.0.14206865
```

The Media3 FFmpeg extension supplies an audio renderer. Its experimental video
renderer is unfinished and does not support any video format. Video continues
to use the Android platform decoders.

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
