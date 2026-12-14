// ISO/IEC 14496-3 DST, one segment per channel. Algorithm reference:
// https://github.com/FFmpeg/FFmpeg/blob/n6.0/libavcodec/dstdec.c
// Decode to interleaved MSB-first DSD, preserving the original bits for USB.
#include <jni.h>
#include <algorithm>
#include <array>
#include <cstdint>
#include <vector>

namespace {
struct Invalid {};
struct Bits {
    const uint8_t* data;
    int remaining;
    int pos = 0;
    int take(int n) {
        if (remaining < n) throw Invalid{};
        remaining -= n;
        int value = 0;
        while (n--) {
            value = value * 2 + ((data[pos / 8] >> (7 - pos % 8)) & 1);
            ++pos;
        }
        return value;
    }
    int rice(int bits) {
        int prefix = 0;
        while (!take(1)) if (++prefix > 4096) throw Invalid{};
        int x = (prefix << bits) + take(bits);
        return x && take(1) ? -x : x;
    }
};
struct Mapping {
    int count = 1;
    int index[6]{};
    Mapping(Bits& b, int channels) {
        if (b.take(1)) return;
        for (int c = 1; c < channels; ++c) {
            int id = b.take(32 - __builtin_clz(count));
            if (id > count) throw Invalid{};
            if (id == count) ++count;
            index[c] = id;
        }
    }
};
using Tables = std::vector<std::vector<int>>;
Tables tables(Bits& b, int count, bool probability) {
    Tables result(count);
    for (auto& row : result) {
        int length = 1 + b.take(probability ? 6 : 7);
        int order = b.take(1) ? 1 + b.take(2) : 0;
        if (order > 3 || order > length) throw Invalid{};
        int rice = 0;
        for (int i = 0; i < length; ++i) {
            int value;
            if (!order || i < order) {
                value = probability ? 1 + b.take(7) : (b.take(9) ^ 256) - 256;
            } else {
                if (i == order) rice = b.take(3);
                int x = -8 * row[i-1];
                if (order == 2) x = 2*x + 8*row[i-2];
                if (order == 3) x = probability ? 3*x + 24*row[i-2] - 8*row[i-3]
                                                : -9*row[i-1] - 5*row[i-2] + 6*row[i-3];
                value = b.rice(rice) - ((x + 4) >> 3);
            }
            if (probability ? (value < 1 || value > 128) : (value < -256 || value > 255)) throw Invalid{};
            row.push_back(value);
        }
    }
    return result;
}
struct Arithmetic {
    Bits& b;
    int range = 4095;
    int code;
    explicit Arithmetic(Bits& bits) : b(bits), code(b.take(12)) {}
    int bit(int p) {
        int split = range - ((range >> 8) | ((range >> 7) & 1)) * p;
        int low = code < split;
        if (low) range = split;
        else { code -= split; range -= split; }
        while (range < 2048) {
            range *= 2;
            // DST may omit trailing zero bits, especially on silence. The output
            // frame length bounds decoding even after the packet ends.
            code = 2 * code + (b.remaining ? b.take(1) : 0);
        }
        return low;
    }
};
struct Predictor {
    int16_t lut[16][256]{};
    explicit Predictor(const std::vector<int>& taps) {
        for (size_t i = 0; i < taps.size(); ++i)
            for (int v = 0; v < 256; ++v)
                lut[i/8][v] += (v & (1 << (i%8))) ? taps[i] : -taps[i];
    }
    int predict(uint64_t lo, uint64_t hi) const {
        int sum = 0;
        for (int i = 0; i < 8; ++i) {
            sum += lut[i][lo & 255] + lut[i+8][hi & 255];
            lo >>= 8;
            hi >>= 8;
        }
        return int16_t(sum);
    }
};

void decodeDst(const uint8_t* data, int size, int channels, uint8_t* dst, int length) {
    if (size < 2 || size > 1048576 || channels < 1 || channels > 6 ||
        length <= 0 || length > 1048576 || length % channels) throw Invalid{};
    if (!(data[0] & 128)) {
        if ((data[0] & 63) || size != length + 1) throw Invalid{};
        std::copy_n(data+1, length, dst);
        return;
    }
    Bits b{data, size * 8};
    if (b.take(4) != 15) throw Invalid{};
    bool shared = b.take(1);
    Mapping fm(b, channels);
    Mapping pm = shared ? fm : Mapping(b, channels);
    bool half[6];
    for (int c = 0; c < channels; ++c) half[c] = b.take(1);
    auto filters = tables(b, fm.count, false);
    auto probs = tables(b, pm.count, true);
    std::vector<Predictor> predictors;
    predictors.reserve(filters.size());
    for (auto& taps : filters) predictors.emplace_back(taps);
    if (b.take(1)) throw Invalid{};
    Arithmetic ar(b);
    int seed = 0;
    for (int i = 0; i < 7; ++i) seed = seed * 2 + ((filters[0][0] >> i) & 1);
    ar.bit(seed + 1);
    std::array<uint64_t,6> lo, hi;
    lo.fill(0xaaaaaaaaaaaaaaaaULL);
    hi = lo;
    std::fill_n(dst, length, 0);
    for (int i = 0; i < length / channels * 8; ++i) {
        for (int c = 0; c < channels; ++c) {
            int id = fm.index[c];
            int pred = predictors[id].predict(lo[c], hi[c]);
            auto& row = probs[pm.index[c]];
            int p = half[c] && i < int(filters[id].size()) ? 128 :
                row[std::min(int(row.size()) - 1, std::abs(pred) >> 3)];
            int bit = (pred < 0) ^ ar.bit(p);
            dst[i/8*channels+c] |= bit << (7-i%8);
            hi[c] = (hi[c] << 1) | (lo[c] >> 63);
            lo[c] = (lo[c] << 1) | bit;
        }
    }
    if (b.remaining > 16) throw Invalid{};
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_ui_music_DstDecoder_decode(JNIEnv* env, jobject, jbyteArray src, jint channels, jbyteArray out) {
    try {
        int n = env->GetArrayLength(src), length = env->GetArrayLength(out);
        std::vector<uint8_t> input(n), output(length);
        env->GetByteArrayRegion(src, 0, n, reinterpret_cast<jbyte*>(input.data()));
        decodeDst(input.data(), n, channels, output.data(), length);
        env->SetByteArrayRegion(out, 0, length, reinterpret_cast<jbyte*>(output.data()));
        return JNI_TRUE;
    } catch (...) { return JNI_FALSE; }
}
