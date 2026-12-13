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
  int64_t budget = INT64_MAX;
  int readsLeft = -1;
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
    if (!r.readsLeft || !r.budget) return AVERROR_EOF;
    if (r.readsLeft > 0) --r.readsLeft;
    length = std::min<int64_t>(length, std::min(r.budget, r.size - r.offset));
    auto bytes = env->NewByteArray(length);
    if (!bytes) return AVERROR(ENOMEM);
    int n = env->CallIntMethod(r.source, r.readAt, r.offset, bytes);
    if (!env->ExceptionCheck() && n > 0 && n <= length)
      env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(dst));
    env->DeleteLocalRef(bytes);
    if (env->ExceptionCheck() || n <= 0 || n > length) return AVERROR(EIO);
    r.budget -= n;
    r.offset += n;
    return n;
  }

  static int64_t seek(void *opaque, int64_t pos, int whence) {
    auto &r = *static_cast<Reader *>(opaque);
    if (whence == AVSEEK_SIZE) return r.size;
    if (whence != SEEK_SET || pos < 0 || pos > r.size) return AVERROR(EINVAL);
    return r.offset = pos;
  }

  bool open(const AVInputFormat *demuxer = nullptr) {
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
    if (demuxer) {
      budget = 12 * 1024 * 1024;  // Includes embedded artwork and container tables.
      readsLeft = 192;
      format->probesize = 32768;
      format->max_analyze_duration = 250000;
      format->max_streams = 64;
    }
    if (avformat_open_input(&format, nullptr, demuxer, nullptr) < 0 ||
        !format->nb_streams || env->ExceptionCheck()) return false;
    if (demuxer) return true;
    // Playback wraps only these codecs as PCM. Keep the larger tag demuxer set out of decoding.
    auto stream = format->streams[0];
    auto id = stream->codecpar->codec_id;
    if (id != AV_CODEC_ID_APE && id != AV_CODEC_ID_WAVPACK && id != AV_CODEC_ID_TAK)
      return false;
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

// Metadata probes use the same readAt handle as playback, without opening a PCM decoder.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hippo_ehviewer_ui_music_AudioTagProbe_probe(
    JNIEnv *env, jobject source, jlong size, jstring name, jlongArray info) {
  const char *id = env->GetStringUTFChars(name, nullptr);
  if (!id) return nullptr;
  auto demuxer = av_find_input_format(id);
  env->ReleaseStringUTFChars(name, id);
  if (!demuxer || size <= 0) return nullptr;
  Reader reader;
  reader.env = env;
  reader.source = source;
  reader.size = size;
  reader.readAt = env->GetMethodID(env->GetObjectClass(source), "readRaw", "(J[B)I");
  if (!reader.readAt || !reader.open(demuxer)) return nullptr;
  auto format = reader.format;
  AVStream *audio = nullptr;
  for (unsigned i = 0; i < format->nb_streams; ++i) {
    if (format->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) {
      audio = format->streams[i];
      break;
    }
  }
  if (!audio) return nullptr;
  // Elementary streams can require frame headers for rate and bitrate estimates.
  if (!audio->codecpar->sample_rate || (audio->duration <= 0 && format->duration <= 0)) {
    reader.budget = std::min<int64_t>(reader.budget, 131072);
    avformat_find_stream_info(format, nullptr);
    if (env->ExceptionCheck()) return nullptr;
  }
  int64_t ms = 0;
  if (audio->duration > 0 && audio->time_base.den > 0)
    ms = av_rescale_q(audio->duration, audio->time_base, AVRational{1, 1000});
  else if (format->duration > 0)
    ms = format->duration / 1000;
  else if (audio->codecpar->bit_rate > 0)
    ms = av_rescale(size, 8000, audio->codecpar->bit_rate);
  jlong values[] = {audio->codecpar->sample_rate, ms};
  env->SetLongArrayRegion(info, 0, 2, values);
  const char *keys[] = {"title", "artist", "album", "album_artist", "track", "disc", "date",
                        "albumartist", "year", "tracknumber", "discnumber", "album artist"};
  constexpr int count = sizeof(keys) / sizeof(keys[0]);
  auto fields = env->NewObjectArray(count + 1, env->FindClass("[B"), nullptr);
  if (!fields) return nullptr;
  auto put = [&](int index, const uint8_t *data, int length) {
    if (!data || length <= 0 || length > 12 * 1024 * 1024 || env->ExceptionCheck()) return;
    auto bytes = env->NewByteArray(length);
    if (!bytes) return;
    env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte *>(data));
    env->SetObjectArrayElement(fields, index, bytes);
    env->DeleteLocalRef(bytes);
  };
  for (int i = 0; i < count; ++i) {
    auto tag = av_dict_get(format->metadata, keys[i], nullptr, 0);
    if (!tag) tag = av_dict_get(audio->metadata, keys[i], nullptr, 0);
    if (tag) put(i, reinterpret_cast<const uint8_t *>(tag->value), strlen(tag->value));
  }
  for (unsigned i = 0; i < format->nb_streams; ++i) {
    auto stream = format->streams[i];
    if (stream->attached_pic.size > 0) {
      put(count, stream->attached_pic.data, stream->attached_pic.size);
      break;
    }
  }
  return fields;
}
