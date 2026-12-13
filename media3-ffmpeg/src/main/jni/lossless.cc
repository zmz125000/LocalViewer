// Seekable PCM for standalone lossless files without a Media3 extractor.
#include <jni.h>
#include <algorithm>
#include <cstring>
#include <memory>
#include <vector>
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libswresample/swresample.h>
}

#define JNI_METHOD(name) Java_com_hippo_ehviewer_ui_music_LosslessSource_##name

namespace {
struct Reader {
  // Only valid during the synchronous open/read call on the invoking thread.
  JNIEnv *env;
  jobject source;
  jmethodID readAt;
  int64_t size, offset = 0;
  AVIOContext *io = nullptr;
  AVFormatContext *format = nullptr;
  AVCodecContext *codec = nullptr;
  AVPacket *packet = av_packet_alloc();
  AVFrame *frame = av_frame_alloc();
  SwrContext *swr = nullptr;
  AVSampleFormat output;
  int input = AV_SAMPLE_FMT_NONE;
  int stride;
  int64_t next = 0;
  std::vector<uint8_t> pcm;

  ~Reader() {
    swr_free(&swr);
    av_packet_free(&packet);
    av_frame_free(&frame);
    avcodec_free_context(&codec);
    avformat_close_input(&format);
    if (io) av_freep(&io->buffer);
    avio_context_free(&io);
  }

  static int read(void *opaque, uint8_t *dst, int length) {
    auto &r = *static_cast<Reader *>(opaque);
    JNIEnv *env = r.env;
    if (env->ExceptionCheck()) return AVERROR(EIO);
    if (r.offset >= r.size) return AVERROR_EOF;
    length = std::min<int64_t>(length, r.size - r.offset);
    auto bytes = env->NewByteArray(length);
    if (!bytes) return AVERROR(ENOMEM);
    int n = env->CallIntMethod(r.source, r.readAt, r.offset, bytes);
    if (!env->ExceptionCheck() && n > 0 && n <= length)
      env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(dst));
    env->DeleteLocalRef(bytes);
    if (env->ExceptionCheck() || n <= 0 || n > length) return AVERROR(EIO);
    r.offset += n;
    return n;
  }

  static int64_t seek(void *opaque, int64_t pos, int whence) {
    auto &r = *static_cast<Reader *>(opaque);
    if (whence == AVSEEK_SIZE) return r.size;
    if (whence != SEEK_SET || pos < 0 || pos > r.size) return AVERROR(EINVAL);
    return r.offset = pos;
  }

  bool open() {
    constexpr int capacity = 65536;
    auto buffer = static_cast<uint8_t *>(av_malloc(capacity));
    if (!buffer) return false;
    io = avio_alloc_context(buffer, capacity, 0, this, read, nullptr, seek);
    if (!io) {
      av_free(buffer);
      return false;
    }
    format = avformat_alloc_context();
    if (!format || !packet || !frame) return false;
    format->pb = io;
    format->flags |= AVFMT_FLAG_CUSTOM_IO;
    if (avformat_open_input(&format, nullptr, nullptr, nullptr) < 0 ||
        !format->nb_streams || env->ExceptionCheck()) return false;
    auto stream = format->streams[0];
    auto params = stream->codecpar;
    int channels = params->ch_layout.nb_channels;
    if (stream->duration <= 0 || stream->duration > INT64_MAX / 64 ||
        channels < 1 || channels > 8 || params->sample_rate <= 0 ||
        params->sample_rate > 768000) return false;
    auto decoder = avcodec_find_decoder(params->codec_id);
    if (!decoder || !(codec = avcodec_alloc_context3(decoder)) ||
        avcodec_parameters_to_context(codec, params) < 0 ||
        avcodec_open2(codec, decoder, nullptr) < 0) return false;
    output = params->bits_per_coded_sample <= 16 ? AV_SAMPLE_FMT_S16 : AV_SAMPLE_FMT_S32;
    stride = channels * av_get_bytes_per_sample(output);
    return true;
  }

  // Packet durations and timestamps in these demuxers are in samples.
  bool fill(int64_t target) {
    if (target < next - static_cast<int64_t>(pcm.size()) / stride ||
        (codec->codec_id == AV_CODEC_ID_APE && target > next + codec->sample_rate)) {
      if (av_seek_frame(format, 0, target, AVSEEK_FLAG_BACKWARD) < 0) return false;
      avcodec_flush_buffers(codec);
      pcm.clear();
      next = -1;
    }
    while (next <= target) {
      int result = avcodec_receive_frame(codec, frame);
      if (result == AVERROR(EAGAIN)) {
        do {
          av_packet_unref(packet);
          if (av_read_frame(format, packet) < 0 || env->ExceptionCheck()) return false;
        } while (packet->stream_index != 0);
        if (next < 0) next = packet->pts;
        if (next < 0 || next > target) return false;
        // The first TAK frame initializes codec parameters even after a cold seek.
        if ((next != 0 || codec->codec_id != AV_CODEC_ID_TAK) &&
            packet->duration > 0 && packet->duration <= target - next) {
          next += packet->duration;
          continue;
        }
        if (avcodec_send_packet(codec, packet) < 0) return false;
        continue;
      }
      if (result < 0 || frame->nb_samples <= 0 || frame->nb_samples > 4194304 ||
          frame->ch_layout.nb_channels != stride / av_get_bytes_per_sample(output) ||
          (input != AV_SAMPLE_FMT_NONE && frame->format != input))
        return false;
      next += frame->nb_samples;
      if (next <= target) continue;
      if (!swr) {
        input = frame->format;
        if (swr_alloc_set_opts2(&swr, &frame->ch_layout, output, frame->sample_rate,
                                &frame->ch_layout, static_cast<AVSampleFormat>(frame->format),
                                frame->sample_rate, 0, nullptr) < 0 || swr_init(swr) < 0)
          return false;
      }
      pcm.resize(frame->nb_samples * stride);
      auto data = pcm.data();
      if (swr_convert(swr, &data, frame->nb_samples,
                      const_cast<const uint8_t **>(frame->extended_data),
                      frame->nb_samples) != frame->nb_samples) return false;
    }
    return true;
  }
};
}  // namespace

extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(openNative)(
    JNIEnv *env, jobject source, jlong size, jlongArray info) {
  std::unique_ptr<Reader> r(new Reader);
  r->env = env;
  r->source = source;
  r->size = size;
  r->readAt = env->GetMethodID(env->GetObjectClass(source), "readRaw", "(J[B)I");
  if (!r->readAt || !r->open() || env->ExceptionCheck()) return 0;
  jlong values[] = {r->format->streams[0]->duration * r->stride, r->codec->sample_rate,
                    r->codec->ch_layout.nb_channels, av_get_bytes_per_sample(r->output) * 8};
  env->SetLongArrayRegion(info, 0, 4, values);
  return reinterpret_cast<jlong>(r.release());
}

extern "C" JNIEXPORT jint JNICALL JNI_METHOD(readNative)(
    JNIEnv *env, jobject source, jlong handle, jlong offset, jbyteArray dst, jint start, jint len) {
  auto r = reinterpret_cast<Reader *>(handle);
  r->env = env;
  r->source = source;
  if (!r->fill(offset / r->stride)) return -1;
  int64_t available = r->next * r->stride - offset;
  if (available <= 0 || available > static_cast<int64_t>(r->pcm.size())) return -1;
  int count = std::min<int64_t>(available, len);
  env->SetByteArrayRegion(dst, start, count,
      reinterpret_cast<jbyte *>(r->pcm.data() + r->pcm.size() - available));
  return count;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(closeNative)(JNIEnv *, jobject, jlong handle) {
  delete reinterpret_cast<Reader *>(handle);
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_METHOD(metadataNative)(
    JNIEnv *env, jobject, jlong handle, jstring key) {
  if (!handle) return nullptr;
  auto format = reinterpret_cast<Reader *>(handle)->format;
  const uint8_t *data = nullptr;
  size_t length = 0;
  if (key) {
    auto name = env->GetStringUTFChars(key, nullptr);
    if (!name) return nullptr;
    auto entry = av_dict_get(format->metadata, name, nullptr, 0);
    env->ReleaseStringUTFChars(key, name);
    if (!entry) return nullptr;
    data = reinterpret_cast<const uint8_t *>(entry->value);
    length = strlen(entry->value);
  } else {
    for (unsigned i = 0; i < format->nb_streams; ++i) {
      auto &pic = format->streams[i]->attached_pic;
      if (pic.size > 0) {
        data = pic.data;
        length = pic.size;
        break;
      }
    }
  }
  if (!length || length > 16 * 1024 * 1024) return nullptr;
  auto result = env->NewByteArray(length);
  if (result) env->SetByteArrayRegion(result, 0, length, reinterpret_cast<const jbyte *>(data));
  return result;
}
