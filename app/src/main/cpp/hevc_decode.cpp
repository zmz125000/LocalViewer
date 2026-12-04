#include "hevc_decode.h"
#include "thumbnail_mapped_input.h"

#include <jni.h>
#include <libde265/de265.h>

#include <algorithm>
#include <atomic>
#include <cstring>
#include <cstdlib>
#include <memory>
#include <thread>
#include <vector>
#include "skcms.h"
#include "linear_color_profile.h"
#include "hdr_encode.h"
#include "hdr_parallel.h"
#include "hevc_tile_render.h"

extern "C" JNIEXPORT jfloat JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_renderHevcTileBuffer(JNIEnv* env, jclass,
        jobject jY, jobject jCb, jobject jCr, jobject jOutput, jintArray jGeometry,
        jfloatArray jLut, jboolean fullRange, jint matrix, jint primaries, jint gamut,
        jboolean encoded, jboolean hlg, jboolean preserveEncodedColor, jboolean sourceBt2020) {
    if (!jY || !jCb || !jCr || !jOutput || !jGeometry || env->GetArrayLength(jGeometry) != 13) return -1.f;
    jint g[13];
    env->GetIntArrayRegion(jGeometry, 0, 13, g);
    if (env->ExceptionCheck()) return -1.f;
    HevcTileRender p{g[0],g[1],g[2],g[3],g[4],g[5],g[6],g[7],g[8],g[9],g[10],g[11],g[12],
        fullRange == JNI_TRUE, matrix, primaries, gamut, encoded == JNI_TRUE, hlg == JNI_TRUE, preserveEncodedColor == JNI_TRUE, sourceBt2020 == JNI_TRUE};
    for (int i : {0,1,2,3,5,6,7,8,11,12}) if (g[i] <= 0 || g[i] > 16384) return -1.f;
    if (p.depth < 8 || p.depth > 16 || p.x < 0 || p.y < 0 || p.output_width > p.source_width || p.output_height > p.source_height ||
        p.copy_width > p.width || p.copy_height > p.height || p.x > p.source_width - p.copy_width || p.y > p.source_height - p.copy_height ||
        p.chroma_width > p.width || p.chroma_height > p.height) return -1.f;
    const auto* y = static_cast<const uint16_t*>(env->GetDirectBufferAddress(jY));
    const auto* cb = static_cast<const uint16_t*>(env->GetDirectBufferAddress(jCb));
    const auto* cr = static_cast<const uint16_t*>(env->GetDirectBufferAddress(jCr));
    auto* output = static_cast<uint16_t*>(env->GetDirectBufferAddress(jOutput));
    if (!y || !cb || !cr || !output || env->GetDirectBufferCapacity(jY) < int64_t(p.width)*p.height ||
        env->GetDirectBufferCapacity(jCb) < int64_t(p.chroma_width)*p.chroma_height ||
        env->GetDirectBufferCapacity(jCr) < int64_t(p.chroma_width)*p.chroma_height ||
        env->GetDirectBufferCapacity(jOutput) < int64_t(p.output_width)*p.output_height*8) return -1.f;
    if (jLut && env->GetArrayLength(jLut) != 65537) return -1.f;
    auto* lut = jLut ? env->GetFloatArrayElements(jLut, nullptr) : nullptr;
    if (jLut && !lut) return -1.f;
    const float peak = render_hevc_tile(y, cb, cr, lut, p, [&](size_t at, float r, float g, float b) {
        if (p.encoded) {
            output[at] = uint16_t(std::lround(std::clamp(r,0.f,1.f)*65535.f));
            output[at+1] = uint16_t(std::lround(std::clamp(g,0.f,1.f)*65535.f));
            output[at+2] = uint16_t(std::lround(std::clamp(b,0.f,1.f)*65535.f));
            output[at+3] = 65535;
        } else {
            output[at] = float_to_half(r); output[at+1] = float_to_half(g); output[at+2] = float_to_half(b); output[at+3] = 0x3c00;
        }
    });
    if (lut) env->ReleaseFloatArrayElements(jLut, lut, JNI_ABORT);
    return peak;
}

namespace {
constexpr size_t kMaxPixels = 64u * 1024u * 1024u;
constexpr size_t kMaxInput = 64u * 1024u * 1024u;

bool copy_picture(const de265_image* image, HevcPlanes& out) {
    out.width = de265_get_image_width(image, 0);
    out.height = de265_get_image_height(image, 0);
    out.depth = de265_get_bits_per_pixel(image, 0);
    out.full_range = de265_get_image_full_range_flag(image);
    out.matrix = de265_get_image_matrix_coefficients(image);
    if (out.width <= 0 || out.height <= 0 || out.width > 16384 || out.height > 16384 ||
        out.depth < 8 || out.depth > 16 ||
        size_t(out.width) * out.height > kMaxPixels) return false;
    const bool mono = de265_get_chroma_format(image) == de265_chroma_mono;
    out.chroma_width = mono ? (out.width + 1) / 2 : de265_get_image_width(image, 1);
    out.chroma_height = mono ? (out.height + 1) / 2 : de265_get_image_height(image, 1);
    if (out.chroma_width <= 0 || out.chroma_height <= 0 ||
        out.chroma_width > out.width || out.chroma_height > out.height) return false;
    const size_t luma_count = size_t(out.width) * out.height;
    const size_t chroma_count = size_t(out.chroma_width) * out.chroma_height;
    out.samples.resize(luma_count + 2 * chroma_count);
    for (int channel = 0; channel < 3; ++channel) {
        const int w = channel == 0 ? out.width : out.chroma_width;
        const int h = channel == 0 ? out.height : out.chroma_height;
        auto* dst = out.samples.data() + (channel == 0 ? 0 : luma_count + (channel - 1) * chroma_count);
        if (mono && channel != 0) {
            std::fill_n(dst, chroma_count, uint16_t(1u << (out.depth - 1)));
            continue;
        }
        if (de265_get_bits_per_pixel(image, channel) != out.depth ||
            de265_get_image_width(image, channel) != w || de265_get_image_height(image, channel) != h) return false;
        int stride = 0;
        const uint8_t* src = de265_get_image_plane(image, channel, &stride);
        const int bytes = out.depth > 8 ? 2 : 1;
        if (!src || stride < w * bytes) return false;
        for (int y = 0; y < h; ++y) {
            const auto* row = src + size_t(y) * stride;
            if (bytes == 2) {
                std::memcpy(dst + size_t(y) * w, row, size_t(w) * 2);
            } else {
                std::copy_n(row, w, dst + size_t(y) * w);
            }
        }
    }
    return true;
}

bool decode_with_decoder(de265_decoder_context* decoder,
                         const uint8_t* csd, size_t csd_size,
                         const uint8_t* picture, size_t picture_size,
                         HevcPlanes& out) {
    if (!csd || !csd_size || csd_size > kMaxInput || !picture || !picture_size || picture_size > kMaxInput) return false;
    if (!de265_isOK(de265_push_data(decoder, csd, static_cast<int>(csd_size), 0, nullptr)) ||
        !de265_isOK(de265_push_data(decoder, picture, static_cast<int>(picture_size), 0, nullptr)) ||
        !de265_isOK(de265_flush_data(decoder))) return false;
    int more = 1;
    for (unsigned step = 0; more && step < 4096; ++step) {
        const auto result = de265_decode(decoder, &more);
        if (const auto* image = de265_peek_next_picture(decoder)) {
            const bool ok = copy_picture(image, out);
            de265_release_next_picture(decoder);
            return ok;
        }
        if (!de265_isOK(result)) return false;
    }
    return false;
}
}  // namespace

extern "C" JNIEXPORT jfloat JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeAndRenderHevcGridBuffer(
        JNIEnv* env, jclass, jobjectArray jCsds, jobjectArray jPictures, jintArray jTileDepths,
        jobject jOutput, jintArray jGeometry, jfloatArray jLut, jboolean hasNclx, jboolean fullRange,
        jint matrix, jint primaries, jint gamut, jboolean encoded, jboolean hlg,
        jboolean preserveEncodedColor, jboolean sourceBt2020) try {
    if (!jCsds || !jPictures || !jTileDepths || !jOutput || !jGeometry ||
        env->GetArrayLength(jGeometry) != 7) return -1.f;
    const jsize tile_count = env->GetArrayLength(jPictures);
    if (tile_count <= 0 || tile_count > 4096 ||
        env->GetArrayLength(jCsds) != tile_count ||
        env->GetArrayLength(jTileDepths) != tile_count) return -1.f;

    jint g[7];
    env->GetIntArrayRegion(jGeometry, 0, 7, g);
    if (env->ExceptionCheck()) return -1.f;
    const int columns = g[0], cell_w = g[1], cell_h = g[2];
    const int source_w = g[3], source_h = g[4], out_w = g[5], out_h = g[6];
    if (columns <= 0 || cell_w <= 0 || cell_h <= 0 ||
        source_w <= 0 || source_w > 16384 || source_h <= 0 || source_h > 16384 ||
        out_w <= 0 || out_w > source_w || out_h <= 0 || out_h > source_h) return -1.f;

    auto* output = static_cast<uint16_t*>(env->GetDirectBufferAddress(jOutput));
    if (!output || env->GetDirectBufferCapacity(jOutput) < int64_t(out_w) * out_h * 8) return -1.f;

    std::vector<jint> tile_depths(static_cast<size_t>(tile_count));
    env->GetIntArrayRegion(jTileDepths, 0, tile_count, tile_depths.data());
    if (env->ExceptionCheck()) return -1.f;

    std::vector<float> lut_copy;
    if (jLut) {
        if (env->GetArrayLength(jLut) != 65537) return -1.f;
        lut_copy.resize(65537);
        env->GetFloatArrayRegion(jLut, 0, 65537, lut_copy.data());
        if (env->ExceptionCheck()) return -1.f;
    }
    const float* lut = lut_copy.empty() ? nullptr : lut_copy.data();

    // Copy compressed tile payloads out of JNI before spawning worker threads.
    std::vector<std::vector<uint8_t>> csds(static_cast<size_t>(tile_count));
    std::vector<std::vector<uint8_t>> pictures(static_cast<size_t>(tile_count));
    for (jsize i = 0; i < tile_count; ++i) {
        auto* jCsd = static_cast<jbyteArray>(env->GetObjectArrayElement(jCsds, i));
        auto* jPic = static_cast<jbyteArray>(env->GetObjectArrayElement(jPictures, i));
        if (!jCsd || !jPic || env->ExceptionCheck()) {
            if (jCsd) env->DeleteLocalRef(jCsd);
            if (jPic) env->DeleteLocalRef(jPic);
            return -1.f;
        }
        const jsize csd_len = env->GetArrayLength(jCsd);
        const jsize pic_len = env->GetArrayLength(jPic);
        if (csd_len <= 0 || pic_len <= 0 || size_t(csd_len) > kMaxInput || size_t(pic_len) > kMaxInput) {
            env->DeleteLocalRef(jCsd);
            env->DeleteLocalRef(jPic);
            return -1.f;
        }
        csds[i].resize(static_cast<size_t>(csd_len));
        pictures[i].resize(static_cast<size_t>(pic_len));
        env->GetByteArrayRegion(jCsd, 0, csd_len, reinterpret_cast<jbyte*>(csds[i].data()));
        env->GetByteArrayRegion(jPic, 0, pic_len, reinterpret_cast<jbyte*>(pictures[i].data()));
        env->DeleteLocalRef(jCsd);
        env->DeleteLocalRef(jPic);
        if (env->ExceptionCheck()) return -1.f;
    }

    const unsigned hw = std::thread::hardware_concurrency();
    const unsigned jobs = std::min<unsigned>(static_cast<unsigned>(tile_count), std::clamp(hw == 0 ? 4u : hw, 1u, 6u));
    std::atomic<size_t> next_tile{0};
    std::atomic<bool> failed{false};
    std::vector<float> worker_peaks(jobs, 1.f);

    const bool has_nclx = hasNclx == JNI_TRUE;
    const bool hdr_full_range = fullRange == JNI_TRUE;
    const bool is_encoded = encoded == JNI_TRUE;
    const bool is_hlg = hlg == JNI_TRUE;
    const bool preserve_encoded = preserveEncodedColor == JNI_TRUE;
    const bool src_bt2020 = sourceBt2020 == JNI_TRUE;

    auto worker = [&](unsigned slot) {
        std::unique_ptr<de265_decoder_context, decltype(&de265_free_decoder)> decoder(
            de265_new_decoder(), de265_free_decoder);
        if (!decoder) {
            failed.store(true, std::memory_order_relaxed);
            return;
        }
        auto* limits = de265_get_security_limits(decoder.get());
        limits->max_image_size_pixels = kMaxPixels;
        limits->max_NAL_size_bytes = kMaxInput;
        de265_set_parameter_bool(decoder.get(), DE265_DECODER_PARAM_SUPPRESS_FAULTY_PICTURES, true);

        HevcPlanes planes;
        bool decoded_any = false;
        float local_peak = 1.f;
        while (!failed.load(std::memory_order_relaxed)) {
            const size_t idx = next_tile.fetch_add(1, std::memory_order_relaxed);
            if (idx >= static_cast<size_t>(tile_count)) break;
            if (decoded_any) de265_reset(decoder.get());
            decoded_any = true;
            if (!decode_with_decoder(decoder.get(), csds[idx].data(), csds[idx].size(),
                                     pictures[idx].data(), pictures[idx].size(), planes) ||
                planes.depth < tile_depths[idx]) {
                failed.store(true, std::memory_order_relaxed);
                return;
            }
            const int col = static_cast<int>(idx) % columns;
            const int row = static_cast<int>(idx) / columns;
            const int x0 = col * cell_w;
            const int y0 = row * cell_h;
            const int copy_w = std::min(planes.width, source_w - x0);
            const int copy_h = std::min(planes.height, source_h - y0);
            if (copy_w <= 0 || copy_h <= 0 || x0 < 0 || y0 < 0 ||
                x0 > source_w - copy_w || y0 > source_h - copy_h) {
                failed.store(true, std::memory_order_relaxed);
                return;
            }
            const bool tile_full_range = has_nclx ? hdr_full_range : (planes.full_range != 0);
            const int tile_matrix = has_nclx ? matrix : (planes.matrix != 2 ? planes.matrix : matrix);
            const HevcTileRender p{
                planes.width, planes.height, planes.chroma_width, planes.chroma_height, planes.depth,
                source_w, source_h, out_w, out_h, x0, y0, copy_w, copy_h,
                tile_full_range, tile_matrix, primaries, gamut,
                is_encoded, is_hlg, preserve_encoded, src_bt2020,
            };
            const size_t luma_count = size_t(planes.width) * planes.height;
            const size_t chroma_count = size_t(planes.chroma_width) * planes.chroma_height;
            const uint16_t* y_ptr = planes.samples.data();
            const uint16_t* cb_ptr = y_ptr + luma_count;
            const uint16_t* cr_ptr = cb_ptr + chroma_count;
            const float tile_peak = render_hevc_tile(y_ptr, cb_ptr, cr_ptr, lut, p, [&](size_t at, float r, float g_val, float b) {
                if (is_encoded) {
                    output[at] = uint16_t(std::lround(std::clamp(r, 0.f, 1.f) * 65535.f));
                    output[at + 1] = uint16_t(std::lround(std::clamp(g_val, 0.f, 1.f) * 65535.f));
                    output[at + 2] = uint16_t(std::lround(std::clamp(b, 0.f, 1.f) * 65535.f));
                    output[at + 3] = 65535;
                } else {
                    output[at] = float_to_half(r);
                    output[at + 1] = float_to_half(g_val);
                    output[at + 2] = float_to_half(b);
                    output[at + 3] = 0x3c00;
                }
            });
            local_peak = std::max(local_peak, tile_peak);
        }
        worker_peaks[slot] = local_peak;
    };

    std::vector<std::thread> threads;
    threads.reserve(jobs > 1 ? jobs - 1 : 0);
    for (unsigned slot = 1; slot < jobs; ++slot) {
        try {
            threads.emplace_back(worker, slot);
        } catch (const std::system_error&) {
            worker(slot);
        }
    }
    worker(0);
    for (auto& t : threads) t.join();
    if (failed.load(std::memory_order_relaxed)) return -1.f;
    float peak = 1.f;
    for (float p : worker_peaks) peak = std::max(peak, p);
    return peak;
} catch (...) {
    return -1.f;
}

bool decode_hevc_annex_b(const uint8_t* csd, size_t csd_size,
                        const uint8_t* picture, size_t picture_size, HevcPlanes& out) {
    if (!csd || !csd_size || csd_size > kMaxInput || !picture || !picture_size || picture_size > kMaxInput) return false;
    std::unique_ptr<de265_decoder_context, decltype(&de265_free_decoder)> decoder(de265_new_decoder(), de265_free_decoder);
    if (!decoder) return false;
    auto* limits = de265_get_security_limits(decoder.get());
    limits->max_image_size_pixels = kMaxPixels;
    limits->max_NAL_size_bytes = kMaxInput;
    de265_set_parameter_bool(decoder.get(), DE265_DECODER_PARAM_SUPPRESS_FAULTY_PICTURES, true);
    const unsigned hw = std::thread::hardware_concurrency();
    const unsigned threads = std::clamp((hw == 0 ? 4u : hw) / 2, 1u, 4u);
    if (!de265_isOK(de265_start_worker_threads(decoder.get(), threads)) ||
        !de265_isOK(de265_push_data(decoder.get(), csd, static_cast<int>(csd_size), 0, nullptr)) ||
        !de265_isOK(de265_push_data(decoder.get(), picture, static_cast<int>(picture_size), 0, nullptr)) ||
        !de265_isOK(de265_flush_data(decoder.get()))) return false;
    int more = 1;
    for (unsigned step = 0; more && step < 4096; ++step) {
        const auto result = de265_decode(decoder.get(), &more);
        if (const auto* image = de265_peek_next_picture(decoder.get())) return copy_picture(image, out);
        if (!de265_isOK(result)) return false;
    }
    return false;
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeHevcAnnexB(
        JNIEnv* env, jclass, jbyteArray jCsd, jbyteArray jPicture, jintArray jInfo) {
    if (!jCsd || !jPicture || !jInfo || env->GetArrayLength(jInfo) < 5) return nullptr;
    const jsize csd_size = env->GetArrayLength(jCsd), picture_size = env->GetArrayLength(jPicture);
    if (csd_size <= 0 || picture_size <= 0 || size_t(csd_size) > kMaxInput || size_t(picture_size) > kMaxInput) return nullptr;
    auto* csd = env->GetByteArrayElements(jCsd, nullptr);
    if (!csd) return nullptr;
    auto* picture = env->GetByteArrayElements(jPicture, nullptr);
    if (!picture) {
        env->ReleaseByteArrayElements(jCsd, csd, JNI_ABORT);
        return nullptr;
    }
    HevcPlanes planes;
    const bool ok = decode_hevc_annex_b(reinterpret_cast<const uint8_t*>(csd), csd_size,
                                       reinterpret_cast<const uint8_t*>(picture), picture_size, planes);
    env->ReleaseByteArrayElements(jCsd, csd, JNI_ABORT);
    env->ReleaseByteArrayElements(jPicture, picture, JNI_ABORT);
    if (!ok) return nullptr;
    const jint info[]{planes.width, planes.height, planes.depth, planes.chroma_width, planes.chroma_height};
    env->SetIntArrayRegion(jInfo, 0, 5, info);
    if (env->GetArrayLength(jInfo) >= 7) {
        const jint color[]{planes.full_range, planes.matrix};
        env->SetIntArrayRegion(jInfo, 5, 2, color);
    }
    auto result = env->NewShortArray(static_cast<jsize>(planes.samples.size()));
    if (result) env->SetShortArrayRegion(result, 0, static_cast<jsize>(planes.samples.size()),
                                        reinterpret_cast<const jshort*>(planes.samples.data()));
    return result;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeHevcAnnexBBuffer(
        JNIEnv* env, jclass, jbyteArray jCsd, jbyteArray jPicture, jintArray jInfo) try {
    if (!jCsd || !jPicture || !jInfo || env->GetArrayLength(jInfo) < 5) return nullptr;
    const jsize csd_size = env->GetArrayLength(jCsd), picture_size = env->GetArrayLength(jPicture);
    if (csd_size <= 0 || picture_size <= 0 || size_t(csd_size) > kMaxInput || size_t(picture_size) > kMaxInput) return nullptr;
    ThumbnailJniBytes csd(env, jCsd);
    if (!csd.data()) return nullptr;
    ThumbnailJniBytes picture(env, jPicture);
    if (!picture.data()) return nullptr;
    HevcPlanes planes;
    const bool ok = decode_hevc_annex_b(csd.data(), csd_size, picture.data(), picture_size, planes);
    csd.reset();
    picture.reset();
    if (!ok) return nullptr;
    const jint info[]{planes.width, planes.height, planes.depth, planes.chroma_width, planes.chroma_height};
    env->SetIntArrayRegion(jInfo, 0, 5, info);
    if (env->GetArrayLength(jInfo) >= 7) {
        const jint color[]{planes.full_range, planes.matrix};
        env->SetIntArrayRegion(jInfo, 5, 2, color);
    }
    const size_t bytes = planes.samples.size() * sizeof(uint16_t);
    void* data = malloc(bytes);
    if (!data) return nullptr;
    memcpy(data, planes.samples.data(), bytes);
    jobject result = env->NewDirectByteBuffer(data, static_cast<jlong>(bytes));
    if (!result) free(data);
    return result;
} catch (...) {
    return nullptr;
}

// ICC-tagged HEIF uses the profile's full TRC and matrix. Transform straight
// encoded RGBA half in place; the caller applies auxiliary alpha afterwards.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_linearizeHeifIcc(JNIEnv* env, jclass,
                                                        jbyteArray jPixels, jbyteArray jIcc,
                                                        jboolean wideGamut) {
    if (!jPixels || !jIcc) return JNI_FALSE;
    const jsize size = env->GetArrayLength(jPixels), icc_size = env->GetArrayLength(jIcc);
    if (size <= 0 || size % 8 || icc_size < 128 || icc_size > 16 * 1024 * 1024) return JNI_FALSE;
    auto* icc = env->GetByteArrayElements(jIcc, nullptr);
    if (!icc) return JNI_FALSE;
    skcms_ICCProfile source{}, dest{};
    bool usable = skcms_Parse(icc, icc_size, &source);
    if (wideGamut == JNI_TRUE) {
        usable = usable && make_linear_bt2020_profile(&dest);
    } else {
        dest = *skcms_sRGB_profile();
        skcms_SetTransferFunction(&dest, skcms_Identity_TransferFunction());
        usable = usable && skcms_MakeUsableAsDestination(&dest);
    }
    auto* pixels = usable ? env->GetByteArrayElements(jPixels, nullptr) : nullptr;
    const bool ok = pixels && skcms_Transform(pixels, skcms_PixelFormat_RGBA_hhhh, skcms_AlphaFormat_Unpremul, &source,
                                            pixels, skcms_PixelFormat_RGBA_hhhh, skcms_AlphaFormat_Unpremul, &dest,
                                            size / 8);
    if (pixels) env->ReleaseByteArrayElements(jPixels, pixels, 0);
    env->ReleaseByteArrayElements(jIcc, icc, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_linearizeHeifIccBuffer(JNIEnv* env, jclass,
                                                        jobject jPixels, jbyteArray jIcc,
                                                        jboolean wideGamut) {
    if (!jPixels || !jIcc) return JNI_FALSE;
    const jlong size = env->GetDirectBufferCapacity(jPixels);
    const jsize icc_size = env->GetArrayLength(jIcc);
    if (size <= 0 || size % 8 || icc_size < 128 || icc_size > 16 * 1024 * 1024) return JNI_FALSE;
    auto* icc = env->GetByteArrayElements(jIcc, nullptr);
    if (!icc) return JNI_FALSE;
    skcms_ICCProfile source{}, dest{};
    bool usable = skcms_Parse(icc, icc_size, &source);
    if (wideGamut == JNI_TRUE) {
        usable = usable && make_linear_bt2020_profile(&dest);
    } else {
        dest = *skcms_sRGB_profile();
        skcms_SetTransferFunction(&dest, skcms_Identity_TransferFunction());
        usable = usable && skcms_MakeUsableAsDestination(&dest);
    }
    void* pixels = usable ? env->GetDirectBufferAddress(jPixels) : nullptr;
    bool ok = false;
    if (pixels) {
        const size_t pixel_count = static_cast<size_t>(size) / 8;
        const unsigned jobs = hdr_pixel_jobs(pixel_count);
        std::atomic<bool> all_ok{true};
        auto* bytes = static_cast<uint8_t*>(pixels);
        hdr_parallel_pixels(pixel_count, jobs, [&](size_t begin, size_t end, unsigned) {
            if (end <= begin) return;
            if (!skcms_Transform(bytes + begin * 8, skcms_PixelFormat_RGBA_hhhh, skcms_AlphaFormat_Unpremul, &source,
                                 bytes + begin * 8, skcms_PixelFormat_RGBA_hhhh, skcms_AlphaFormat_Unpremul, &dest,
                                 end - begin)) {
                all_ok.store(false, std::memory_order_relaxed);
            }
        });
        ok = all_ok.load(std::memory_order_relaxed);
    }
    env->ReleaseByteArrayElements(jIcc, icc, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}
