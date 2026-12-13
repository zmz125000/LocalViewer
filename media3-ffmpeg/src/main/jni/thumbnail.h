#pragma once

#include <jni.h>
extern "C" {
#include <libavcodec/avcodec.h>
}

#define THUMB(type, name) extern "C" JNIEXPORT type JNICALL \
  Java_com_hippo_ehviewer_library_videothumb_FfmpegThumbnail_##name

jintArray decodeThumbnail(JNIEnv *env, const AVCodecParameters *params, const AVPacket *packet,
                          int edge, float aspect);
