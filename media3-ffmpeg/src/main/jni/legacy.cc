#include "thumbnail.h"
#include <memory>
#include <vector>
extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/intreadwrite.h>
}

namespace {
struct Legacy {
  AVFormatContext *format = avformat_alloc_context();
  AVIOContext *io = nullptr;
  AVPacket *pkt = av_packet_alloc();
  JNIEnv *env = nullptr;
  jobject source = nullptr;
  jmethodID readAt, track, sample;
  int64_t size, offset = 0, start = 0;
  std::vector<int64_t> next;
  int thumbnailStream = -1, attempts = 0;
  int64_t firstPts = AV_NOPTS_VALUE;
  ~Legacy() {
    av_packet_free(&pkt);
    avformat_close_input(&format);
    if (io) av_freep(&io->buffer);
    avio_context_free(&io);
  }

  static int read(void *opaque, uint8_t *dst, int length) {
    auto &l = *static_cast<Legacy *>(opaque);
    if (l.size >= 0 && l.offset >= l.size) return AVERROR_EOF;
    auto e = l.env;
    if (e->ExceptionCheck()) return AVERROR(EIO);
    auto data = e->NewByteArray(length);
    if (!data) return AVERROR(ENOMEM);
    int n = e->CallIntMethod(l.source, l.readAt, static_cast<jlong>(l.offset), data);
    if (!e->ExceptionCheck() && n > 0 && n <= length)
      e->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte *>(dst));
    e->DeleteLocalRef(data);
    if (e->ExceptionCheck() || n > length) return AVERROR(EIO);
    if (n <= 0) return AVERROR_EOF;
    l.offset += n;
    return n;
  }

  static int64_t seek(void *opaque, int64_t pos, int whence) {
    auto &l = *static_cast<Legacy *>(opaque);
    if (whence == AVSEEK_SIZE) return l.size;
    if (whence != SEEK_SET || pos < 0 || pos > l.size) return AVERROR(EINVAL);
    return l.offset = pos;
  }

  bool openInput(bool thumbnail, const AVInputFormat *demuxer = nullptr) {
    readAt = env->GetMethodID(env->GetObjectClass(source), "readAt", "(J[B)I");
    if (!readAt || !format || !pkt) return false;
    auto buf = static_cast<uint8_t *>(av_malloc(65536));
    if (!buf) return false;
    io = avio_alloc_context(buf, 65536, 0, this, read, nullptr, size > 0 ? seek : nullptr);
    if (!io) {
      av_free(buf);
      return false;
    }
    format->flags |= AVFMT_FLAG_CUSTOM_IO | AVFMT_FLAG_GENPTS;
    format->pb = io;
    format->max_streams = 64;
    format->probesize = thumbnail ? 262144 : 2 * 1024 * 1024;
    format->max_analyze_duration = thumbnail ? 250000 : 1500000;
    if (thumbnail) {
      format->skip_estimate_duration_from_pts = 1;
      format->max_index_size = 1024 * 1024;
    }
    if (avformat_open_input(&format, nullptr, demuxer, nullptr) < 0 ||
        env->ExceptionCheck()) return false;
    // MPEG-PS identifies its video codec by probing elementary streams.
    if (thumbnail && strcmp(format->iformat->name, "mpeg")) return true;
    return avformat_find_stream_info(format, nullptr) >= 0 && !env->ExceptionCheck();
  }

  // DVD substreams can first appear well after the initial probe. Use the
  // physical subpicture number from the IFO rather than discovery order.
  static int trackId(const AVStream *st) {
    return st->codecpar->codec_id == AV_CODEC_ID_DVD_SUBTITLE ?
        0x100 + (st->id & 31) : st->index;
  }

  bool open(const AVInputFormat *demuxer) {
    bool audioOnly = demuxer != nullptr;
    if (!openInput(false, demuxer)) return false;
    auto cls = env->GetObjectClass(source);
    track = env->GetMethodID(cls, "track", "(IZLjava/lang/String;II[BLjava/lang/String;FI)V");
    sample = env->GetMethodID(cls, "sample", "(IJZ[B)V");
    if (!track || !sample) return false;
    start = format->start_time == AV_NOPTS_VALUE ? 0 : format->start_time;
    next.resize(format->nb_streams);
    bool supported = false;
    for (unsigned i = 0; i < format->nb_streams; ++i) {
      auto st = format->streams[i];
      auto p = st->codecpar;
      bool picture = p->codec_type == AVMEDIA_TYPE_VIDEO;
      const char *bitmap = p->codec_id == AV_CODEC_ID_HDMV_PGS_SUBTITLE ? "pgs" :
                           p->codec_id == AV_CODEC_ID_DVD_SUBTITLE ? "vobsub" : nullptr;
      if (audioOnly && p->codec_type != AVMEDIA_TYPE_AUDIO) continue;
      if ((!picture && !bitmap && p->codec_type != AVMEDIA_TYPE_AUDIO) ||
          (st->disposition & AV_DISPOSITION_ATTACHED_PIC)) continue;
      auto decoder = avcodec_find_decoder(p->codec_id);
      // HEVC transport packets are split by libavcodec's parser and decoded by MediaCodec.
      bool hevc = picture && p->codec_id == AV_CODEC_ID_HEVC && !strcmp(format->iformat->name, "mpegts");
      if ((!bitmap && !decoder && !hevc) || p->extradata_size < 0 || p->extradata_size > 4194304) continue;
      int prefix = p->codec_id == AV_CODEC_ID_COOK || p->codec_id == AV_CODEC_ID_WMAV1 || p->codec_id == AV_CODEC_ID_WMAV2 ||
                   p->codec_id == AV_CODEC_ID_WMAPRO || p->codec_id == AV_CODEC_ID_WMALOSSLESS ? 8 : 0;
      auto extra = env->NewByteArray(prefix + p->extradata_size);
      if (!extra) return false;
      if (prefix) {
        uint8_t header[8];
        AV_WL32(header, p->block_align);
        AV_WL32(header + 4, p->bit_rate);
        env->SetByteArrayRegion(extra, 0, prefix, reinterpret_cast<jbyte *>(header));
      }
      if (p->extradata_size)
        env->SetByteArrayRegion(extra, prefix, p->extradata_size, reinterpret_cast<jbyte *>(p->extradata));
      const char *codec = bitmap ? bitmap : hevc ? "hevc" : decoder->name;
      if (p->codec_id == AV_CODEC_ID_DTS) {
        if (p->profile == AV_PROFILE_DTS_HD_MA || p->codec_tag == 0x86) codec = "dtsl";
        else if (p->profile == AV_PROFILE_DTS_HD_HRA || p->codec_tag == 0x85) codec = "dtsh";
      }
      auto name = env->NewStringUTF(codec);
      auto lang = av_dict_get(st->metadata, "language", nullptr, 0);
      auto language = env->NewStringUTF(lang && strspn(lang->value, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-") == strlen(lang->value) ? lang->value : "");
      AVRational sar = picture ? av_guess_sample_aspect_ratio(format, st, nullptr) : AVRational{1,1};
      env->CallVoidMethod(source, track, trackId(st), picture, name,
                          picture ? p->width : p->sample_rate,
                          picture ? p->height : p->ch_layout.nb_channels, extra, language,
                          sar.num > 0 && sar.den > 0 ? av_q2d(sar) : 1., st->id);
      env->DeleteLocalRef(name);
      env->DeleteLocalRef(language);
      env->DeleteLocalRef(extra);
      if (env->ExceptionCheck()) return false;
      supported |= audioOnly || picture;
    }
    return supported;
  }
};
}

#define LEGACY(type, name) extern "C" JNIEXPORT type JNICALL \
  Java_com_hippo_ehviewer_ui_player_LegacyVideoExtractor_##name

LEGACY(jlong, open)(JNIEnv *env, jobject source, jlong size, jlongArray info, jstring demuxerName) {
  std::unique_ptr<Legacy> l(new Legacy);
  l->env = env;
  l->source = source;
  l->size = size;
  const AVInputFormat *demuxer = nullptr;
  if (demuxerName) {
    const char *name = env->GetStringUTFChars(demuxerName, nullptr);
    if (!name) return 0;
    demuxer = av_find_input_format(name);
    env->ReleaseStringUTFChars(demuxerName, name);
    if (!demuxer) return 0;
  }
  if (!l->open(demuxer)) return 0;
  jlong values[] = {l->format->duration, l->offset};
  env->SetLongArrayRegion(info, 0, 2, values);
  return reinterpret_cast<jlong>(l.release());
}

LEGACY(jlong, readPacket)(JNIEnv *env, jobject source, jlong handle, jlong seekUs) {
  auto &l = *reinterpret_cast<Legacy *>(handle);
  l.env = env;
  l.source = source;
  if (seekUs >= 0) {
    // MPEG-PS seeks land on a PES packet that may follow the preceding I-frame.
    // Allow a GOP of preroll and let Media3 discard frames before the target.
    if (!strcmp(l.format->iformat->name, "mpeg")) seekUs = std::max<jlong>(0, seekUs - 1000000);
    if (av_seek_frame(l.format, -1, av_sat_add64(l.start, seekUs), AVSEEK_FLAG_BACKWARD) < 0 ||
        env->ExceptionCheck()) return -2;
    std::fill(l.next.begin(), l.next.end(), seekUs);
  }
  auto p = l.pkt;
  int status = av_read_frame(l.format, p);
  if (status < 0) return status == AVERROR_EOF ? -1 : -2;
  int i = p->stream_index;
  if (l.format->nb_streams > l.next.size()) l.next.resize(l.format->nb_streams);
  if (!env->ExceptionCheck() && i >= 0 && static_cast<size_t>(i) < l.next.size() && p->size > 0) {
    auto st = l.format->streams[i];
    int64_t pts = p->pts == AV_NOPTS_VALUE ? p->dts : p->pts;
    int64_t time = pts == AV_NOPTS_VALUE ? l.next[i] :
        av_sat_sub64(av_rescale_q(pts, st->time_base, AV_TIME_BASE_Q), l.start);
    l.next[i] = av_sat_add64(time, av_rescale_q(p->duration, st->time_base, AV_TIME_BASE_Q));
    // The first PES packet after a program-stream seek can begin mid-frame.
    // Do not queue partial audio as sync samples.
    auto codec = st->codecpar->codec_id;
    if (!strcmp(l.format->iformat->name, "mpeg") &&
        (((codec == AV_CODEC_ID_MP2 || codec == AV_CODEC_ID_MP3) &&
          (p->size < 4 || p->data[0] != 0xff || (p->data[1] & 0xe0) != 0xe0)) ||
         ((codec == AV_CODEC_ID_AC3 || codec == AV_CODEC_ID_EAC3) &&
          (p->size < 2 || AV_RB16(p->data) != 0x0b77)))) {
      av_packet_unref(p);
      return l.offset;
    }
    auto data = env->NewByteArray(p->size);
    if (data) {
      env->SetByteArrayRegion(data, 0, p->size, reinterpret_cast<jbyte *>(p->data));
      env->CallVoidMethod(source, l.sample, Legacy::trackId(st), static_cast<jlong>(time),
                          st->codecpar->codec_type == AVMEDIA_TYPE_AUDIO || (p->flags & AV_PKT_FLAG_KEY), data);
      env->DeleteLocalRef(data);
    }
  }
  av_packet_unref(p);
  return l.offset;
}

LEGACY(void, close)(JNIEnv *, jobject, jlong handle) {
  delete reinterpret_cast<Legacy *>(handle);
}

// Keep the packet alive between the fetch and decode slots. No I/O during decode.
THUMB(jlong, open)(JNIEnv *env, jobject source, jlong size) {
  std::unique_ptr<Legacy> l(new Legacy);
  l->env = env;
  l->source = source;
  l->size = size;
  if (!l->openInput(true)) return 0;
  for (unsigned i = 0; i < l->format->nb_streams; ++i) {
    auto st = l->format->streams[i];
    if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO ||
        (st->disposition & AV_DISPOSITION_ATTACHED_PIC)) st->discard = AVDISCARD_ALL;
  }
  return reinterpret_cast<jlong>(l.release());
}

THUMB(jint, nextPacket)(JNIEnv *env, jobject source, jlong handle) {
  auto &l = *reinterpret_cast<Legacy *>(handle);
  l.env = env;
  l.source = source;
  av_packet_unref(l.pkt);
  // Keep the first probe cheap. On a poor frame, spread retries across the
  // movie. Avoid generic binary seeks on unindexed streams over the network.
  int64_t target = AV_NOPTS_VALUE;
  if (l.thumbnailStream >= 0 && l.firstPts != AV_NOPTS_VALUE) {
    auto st = l.format->streams[l.thumbnailStream];
    auto name = l.format->iformat->name;
    bool indexed = !strcmp(name, "avi") || !strcmp(name, "asf") ||
                   !strncmp(name, "matroska", 8) || !strncmp(name, "mov,", 4);
    int seconds = indexed ? (l.attempts == 1 ? 30 : 120) : (l.attempts == 1 ? 2 : 8);
    int64_t delta = av_rescale_q(seconds, AVRational{1, 1}, st->time_base);
    int64_t duration = st->duration;
    if (duration <= 0 && l.format->duration > 0)
      duration = av_rescale_q(l.format->duration, AV_TIME_BASE_Q, st->time_base);
    if (duration > 0)
      delta = std::min(delta, av_rescale(duration, l.attempts == 1 ? 4 : 8, 10));
    target = av_sat_add64(l.firstPts, delta);
    if (indexed) {
      av_seek_frame(l.format, l.thumbnailStream, target, AVSEEK_FLAG_BACKWARD);
      if (env->ExceptionCheck()) return 0;
    }
  }
  ++l.attempts;
  // Retain a usable sync packet even if the target exceeds EOF or the read cap.
  AVPacket *previous = nullptr;
  for (int n = 0; n < 512; ++n) {
    if (av_read_frame(l.format, l.pkt) < 0 || env->ExceptionCheck()) break;
    auto st = l.format->streams[l.pkt->stream_index];
    auto p = st->codecpar;
    if (p->codec_type == AVMEDIA_TYPE_VIDEO && !(st->disposition & AV_DISPOSITION_ATTACHED_PIC) &&
        (l.pkt->flags & AV_PKT_FLAG_KEY) && l.pkt->size > 0 &&
        p->extradata_size >= 0 && p->extradata_size <= 4194304 && avcodec_find_decoder(p->codec_id)) {
      int64_t pts = l.pkt->pts == AV_NOPTS_VALUE ? l.pkt->dts : l.pkt->pts;
      if (l.thumbnailStream < 0) {
        l.thumbnailStream = st->index;
        l.firstPts = pts;
      }
      if (pts == AV_NOPTS_VALUE || pts >= target) {
        av_packet_free(&previous);
        return l.pkt->size;
      }
      if (!previous) previous = av_packet_alloc();
      if (!previous) return l.pkt->size;
      av_packet_unref(previous);
      av_packet_move_ref(previous, l.pkt);
    }
    av_packet_unref(l.pkt);
  }
  if (!previous) return 0;
  av_packet_unref(l.pkt);
  av_packet_move_ref(l.pkt, previous);
  av_packet_free(&previous);
  return l.pkt->size;
}

THUMB(jintArray, decodePacket)(JNIEnv *env, jobject, jlong handle, jint edge) {
  auto &l = *reinterpret_cast<Legacy *>(handle);
  auto st = l.format->streams[l.pkt->stream_index];
  auto sar = av_guess_sample_aspect_ratio(l.format, st, nullptr);
  return decodeThumbnail(env, st->codecpar, l.pkt, edge,
                         sar.num > 0 && sar.den > 0 ? av_q2d(sar) : 1.f);
}

THUMB(void, close)(JNIEnv *, jobject, jlong handle) {
  delete reinterpret_cast<Legacy *>(handle);
}

// Header-only probe. MOV handles both Nero chpl and QuickTime chapter tracks.
extern "C" JNIEXPORT void JNICALL
Java_com_hippo_ehviewer_ui_player_ContainerChapters_probe(JNIEnv *env, jobject source, jlong size) {
  Legacy l;
  l.env = env;
  l.source = source;
  l.size = size;
  if (!l.openInput(true)) return;
  auto add = env->GetMethodID(env->GetObjectClass(source), "add", "(J[B)V");
  if (!add) return;
  for (unsigned i = 0; i < l.format->nb_chapters && i < 4096; ++i) {
    auto c = l.format->chapters[i];
    if (c->start < 0 || c->time_base.den <= 0) continue;
    auto ms = av_rescale_q(c->start, c->time_base, AVRational{1, 1000});
    auto title = av_dict_get(c->metadata, "title", nullptr, 0);
    const char *text = title ? title->value : "";
    auto n = static_cast<jsize>(strnlen(text, 4096));
    auto bytes = env->NewByteArray(n);
    if (!bytes) return;
    env->SetByteArrayRegion(bytes, 0, n, reinterpret_cast<const jbyte *>(text));
    env->CallVoidMethod(source, add, static_cast<jlong>(ms), bytes);
    env->DeleteLocalRef(bytes);
    if (env->ExceptionCheck()) return;
  }
}
