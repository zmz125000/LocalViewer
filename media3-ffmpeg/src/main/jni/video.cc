#include "thumbnail.h"
#include <algorithm>
#include <cmath>
#include <vector>
#include <jni.h>
#include <memory>
#ifdef __ANDROID__
#include <android/native_window_jni.h>
#endif
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/opt.h>
#include <libswscale/swscale.h>
}

namespace {
struct Video {
  AVCodecContext *codec = nullptr;
  AVPacket *packet = av_packet_alloc();
  AVFrame *frame = av_frame_alloc();
  SwsContext *scale = nullptr;
  // AVI and Matroska VFW timestamps describe decode slots. Assign them in display order
  // after the decoder reorders B frames, regardless of the video codec.
  bool decodeTimeSlots = false;
  // Packed DivX puts a reference picture and a B-picture in one AVI slot,
  // then a placeholder in the next. The decoder returns pictures in display
  // order but their packet PTS can be swapped. Keep the original time slots.
  std::vector<int64_t> slots;

  void accepted(int64_t time) {
    if (!decodeTimeSlots && codec->codec_id != AV_CODEC_ID_MPEG4) return;
    // Bound the backlog even when damaged packets produce no picture.
    if (slots.size() == 32) slots.erase(slots.begin());
    slots.insert(std::upper_bound(slots.begin(), slots.end(), time), time);
  }

  int64_t presentationTime() {
    if (slots.empty()) return frame->best_effort_timestamp;
    int64_t time = slots.front();
    slots.erase(slots.begin());
    if (decodeTimeSlots) return time;
    int64_t packed = 0;
    if (av_opt_get_int(codec->priv_data, "divx_packed", 0, &packed) == 0 && packed)
      return time;
    return frame->best_effort_timestamp;
  }

  ~Video() {
    sws_freeContext(scale);
    av_frame_free(&frame);
    av_packet_free(&packet);
    avcodec_free_context(&codec);
  }

  bool draw(uint8_t *pixels, int stride, int outW, int outH, AVPixelFormat output) {
    int w = frame->width, h = frame->height;
    scale = sws_getCachedContext(scale, w, h, static_cast<AVPixelFormat>(frame->format),
                                 outW, outH, output, SWS_BILINEAR, nullptr, nullptr, nullptr);
    if (!scale) return false;
    const int *matrix = sws_getCoefficients(frame->colorspace == AVCOL_SPC_BT709 ||
        (frame->colorspace == AVCOL_SPC_UNSPECIFIED && h >= 720) ? SWS_CS_ITU709 : SWS_CS_DEFAULT);
    sws_setColorspaceDetails(scale, matrix, frame->color_range == AVCOL_RANGE_JPEG,
                             matrix, 1, 0, 65536, 65536);
    uint8_t *dest[4] = {pixels};
    int lines[4] = {stride};
    return sws_scale(scale, frame->data, frame->linesize, 0, h, dest, lines) == outH;
  }
};
}

#define VIDEO(type, name) extern "C" JNIEXPORT type JNICALL \
  Java_androidx_media3_decoder_ffmpeg_ExperimentalFfmpegVideoRenderer_##name

VIDEO(jlong, open)(JNIEnv *env, jclass, jstring name, jint width, jint height, jbyteArray extra, jboolean decodeTimeSlots) {
  auto chars = env->GetStringUTFChars(name, nullptr);
  if (!chars) return 0;
  auto decoder = avcodec_find_decoder_by_name(chars);
  env->ReleaseStringUTFChars(name, chars);
  if (!decoder || decoder->type != AVMEDIA_TYPE_VIDEO) return 0;
  std::unique_ptr<Video> v(new Video);
  v->decodeTimeSlots = decodeTimeSlots;
  auto c = v->codec = avcodec_alloc_context3(decoder);
  if (!c || !v->frame || !v->packet) return 0;
  if (width > 0 && height > 0) {
    c->width = width;
    c->height = height;
  }
  c->max_pixels = 4096 * 2304;
  c->thread_count = 4;
  c->pkt_timebase = AVRational{1, 1000000};
  int size = env->GetArrayLength(extra);
  if (size) {
    c->extradata = static_cast<uint8_t *>(av_mallocz(size + AV_INPUT_BUFFER_PADDING_SIZE));
    if (!c->extradata) return 0;
    c->extradata_size = size;
    env->GetByteArrayRegion(extra, 0, size, reinterpret_cast<jbyte *>(c->extradata));
    if (env->ExceptionCheck()) return 0;
  }
  if (avcodec_open2(c, decoder, nullptr) < 0) return 0;
  return reinterpret_cast<jlong>(v.release());
}

VIDEO(jint, send)(JNIEnv *env, jclass, jlong handle, jobject data, jint size, jlong time) {
  auto &v = *reinterpret_cast<Video *>(handle);
  if (size && !v.packet->size) {
    auto bytes = env->GetDirectBufferAddress(data);
    if (!bytes || env->GetDirectBufferCapacity(data) < size ||
        av_new_packet(v.packet, size) < 0) return AVERROR(ENOMEM);
    memcpy(v.packet->data, bytes, size);
    v.packet->pts = time;
  }
  int result = avcodec_send_packet(v.codec, size ? v.packet : nullptr);
  if (result == AVERROR(EAGAIN)) return 0;
  if (result == 0 && size) v.accepted(v.packet->pts);
  av_packet_unref(v.packet);
  return result == AVERROR_INVALIDDATA || result == 0 ? 1 : result;
}

VIDEO(jint, receive)(JNIEnv *env, jclass, jlong handle, jlongArray info) {
  auto &v = *reinterpret_cast<Video *>(handle);
  for (int skipped = 0; skipped < 32; ++skipped) {
    int result = avcodec_receive_frame(v.codec, v.frame);
    // Frame-threaded decoders report packet-level AVERROR_INVALIDDATA asynchronously here
    // (e.g. open-GOP leading frames or unpaired fields in MPEG-TS); skip like send() does.
    if (result == AVERROR_INVALIDDATA) continue;
    if (result == AVERROR(EAGAIN)) return 0;
    if (result == AVERROR_EOF) return 2;
    if (result < 0) return result;
    jlong values[] = {v.presentationTime(), v.frame->width, v.frame->height,
                      (v.frame->flags & AV_FRAME_FLAG_INTERLACED)
                          ? ((v.frame->flags & AV_FRAME_FLAG_TOP_FIELD_FIRST) ? 1 : 2) : 0};
    env->SetLongArrayRegion(info, 0, 4, values);
    return 1;
  }
  return 0;
}

#ifdef __ANDROID__
VIDEO(jboolean, render)(JNIEnv *env, jclass, jlong handle, jobject surface, jint rotation, jint deinterlaceMode) {
  auto &v = *reinterpret_cast<Video *>(handle);
  auto window = ANativeWindow_fromSurface(env, surface);
  if (!window) return false;
  int transform = rotation == 90 ? ANATIVEWINDOW_TRANSFORM_ROTATE_90 :
                  rotation == 180 ? ANATIVEWINDOW_TRANSFORM_ROTATE_180 :
                  rotation == 270 ? ANATIVEWINDOW_TRANSFORM_ROTATE_270 : 0;
  ANativeWindow_setBuffersTransform(window, transform);
  int w = v.frame->width, h = v.frame->height;
  ANativeWindow_Buffer buffer;
  bool ok = false;
  if ((ANativeWindow_getWidth(window) == w && ANativeWindow_getHeight(window) == h &&
       ANativeWindow_getFormat(window) == WINDOW_FORMAT_RGBA_8888) ||
      !ANativeWindow_setBuffersGeometry(window, w, h, WINDOW_FORMAT_RGBA_8888)) {
    if (!ANativeWindow_lock(window, &buffer, nullptr)) {
      ok = buffer.width == w && buffer.height == h && buffer.format == WINDOW_FORMAT_RGBA_8888 &&
           v.draw(static_cast<uint8_t *>(buffer.bits), buffer.stride * 4, w, h, AV_PIX_FMT_RGBA);
      // Reconstruct missing lines from the retained field before surface rotation.
      if (ok && deinterlaceMode && h > 1) {
        auto *pixels = static_cast<uint8_t *>(buffer.bits);
        const int pitch = buffer.stride * 4;
        for (int y = deinterlaceMode == 1 ? 1 : 0; y < h; y += 2) {
          auto *row = pixels + y * pitch;
          const auto *above = y ? row - pitch : row + pitch;
          const auto *below = y + 1 < h ? row + pitch : above;
          for (int x = 0; x < w * 4; ++x) row[x] = (above[x] + below[x] + 1) >> 1;
        }
      }
      ok = !ANativeWindow_unlockAndPost(window) && ok;
    }
  }
  ANativeWindow_release(window);
  return ok;
}
#endif

VIDEO(void, reset)(JNIEnv *, jclass, jlong handle) {
  auto &v = *reinterpret_cast<Video *>(handle);
  av_packet_unref(v.packet);
  av_frame_unref(v.frame);
  v.slots.clear();
  avcodec_flush_buffers(v.codec);
}

VIDEO(void, close)(JNIEnv *, jclass, jlong handle) {
  delete reinterpret_cast<Video *>(handle);
}

namespace {
// Decode one sync picture with no frame-thread delay. Scale before crossing JNI.
jintArray thumbnail(JNIEnv *env, Video &v, int edge, float aspect) {
  int status = avcodec_receive_frame(v.codec, v.frame);
  if (status == AVERROR(EAGAIN)) {
    avcodec_send_packet(v.codec, nullptr);
    status = avcodec_receive_frame(v.codec, v.frame);
  }
  if (status < 0 || edge < 1 || edge > 2048) return nullptr;
  if (aspect == 1.f && v.frame->sample_aspect_ratio.den > 0)
    aspect = av_q2d(v.frame->sample_aspect_ratio);
  if (!(aspect > 0 && aspect <= 32)) aspect = 1;
  double width = v.frame->width * aspect, height = v.frame->height;
  double scale = std::min(1., edge / std::max(width, height));
  int w = std::max(1, static_cast<int>(std::round(width * scale)));
  int h = std::max(1, static_cast<int>(std::round(height * scale)));
  int stride = (w + 15) & ~15;
  std::vector<jint> pixels(stride * h + 16);
  if (!v.draw(reinterpret_cast<uint8_t *>(pixels.data()), stride * 4, w, h, AV_PIX_FMT_BGRA))
    return nullptr;
  // Little-endian BGRA words are Android ARGB colors. Prefix dimensions and stride.
  jint header[] = {w, h, stride};
  auto result = env->NewIntArray(3 + stride * h);
  if (result) {
    env->SetIntArrayRegion(result, 0, 3, header);
    env->SetIntArrayRegion(result, 3, stride * h, pixels.data());
  }
  return result;
}

bool prepare(Video &v, const AVCodec *decoder) {
  if (!decoder || decoder->type != AVMEDIA_TYPE_VIDEO || !v.packet || !v.frame) return false;
  v.codec = avcodec_alloc_context3(decoder);
  if (!v.codec) return false;
  v.codec->thread_count = 1;
  v.codec->max_pixels = 4096 * 2304;
  return true;
}
}

jintArray decodeThumbnail(JNIEnv *env, const AVCodecParameters *params, const AVPacket *packet,
                          int edge, float aspect) {
  Video v;
  if (!prepare(v, avcodec_find_decoder(params->codec_id)) ||
      avcodec_parameters_to_context(v.codec, params) < 0 ||
      avcodec_open2(v.codec, v.codec->codec, nullptr) < 0 ||
      avcodec_send_packet(v.codec, packet) < 0) return nullptr;
  return thumbnail(env, v, edge, aspect);
}

THUMB(jintArray, decodeIndexed)(JNIEnv *env, jobject, jstring name, jint width, jint height,
                                jbyteArray extra, jobjectArray units, jint edge, jfloat aspect) {
  auto chars = env->GetStringUTFChars(name, nullptr);
  if (!chars) return nullptr;
  auto decoder = avcodec_find_decoder_by_name(chars);
  env->ReleaseStringUTFChars(name, chars);
  Video v;
  if (!prepare(v, decoder)) return nullptr;
  auto c = v.codec;
  if (width > 0 && height > 0) {
    c->width = width;
    c->height = height;
  }
  int size = env->GetArrayLength(extra);
  if (size) {
    c->extradata = static_cast<uint8_t *>(av_mallocz(size + AV_INPUT_BUFFER_PADDING_SIZE));
    if (!c->extradata) return nullptr;
    c->extradata_size = size;
    env->GetByteArrayRegion(extra, 0, size, reinterpret_cast<jbyte *>(c->extradata));
    if (env->ExceptionCheck()) return nullptr;
  }
  if (avcodec_open2(c, decoder, nullptr) < 0) return nullptr;
  for (int i = 0; i < env->GetArrayLength(units); ++i) {
    auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(units, i));
    if (!bytes) return nullptr;
    int n = env->GetArrayLength(bytes);
    if (!n || av_new_packet(v.packet, n) < 0) return nullptr;
    env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(v.packet->data));
    env->DeleteLocalRef(bytes);
    if (env->ExceptionCheck()) return nullptr;
    v.packet->flags |= AV_PKT_FLAG_KEY;
    int status = avcodec_send_packet(c, v.packet);
    av_packet_unref(v.packet);
    if (status == AVERROR(EAGAIN)) break;
    if (status < 0) return nullptr;
  }
  return thumbnail(env, v, edge, aspect);
}
