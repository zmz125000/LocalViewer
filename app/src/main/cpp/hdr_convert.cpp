#include "decoded_image_info.h"
#include "working_pixels.h"
/*
 * JPEG XR / HDR raster → Ultra HDR JPEG via libultrahdr.
 * JNI: com.hippo.ehviewer.jni.HdrConvertKt
 */
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include "thumbnail_mapped_input.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <limits>
#include <memory>
#include <string>
#include <vector>
#include <utility>

#include "hdr_encode.h"
#include "sdr_tone_map.h"
#include "mpcvr_tone_map.h"
#include "reader_pixels.h"
#include "hdr_parallel.h"
#include "ultrahdr_api.h"
// Internal libultrahdr: build Display P3 / 709 ICC for baseline JPEG APP2.
#include "ultrahdr/icc.h"
// skcms (libjxl third_party) — honor JXR embedded color context (ICC).
#include "skcms.h"
#include "linear_color_profile.h"
// ultrahdrcommon.h may stub ALOG* to no-ops — restore Android logging for this TU.
#ifdef ALOGE
#undef ALOGE
#endif
#ifdef ALOGI
#undef ALOGI
#endif

// libjpeg-turbo (built as libultrahdr dep) — baseline SDR JPEG only.
extern "C" {
#include "jpeglib.h"
}
#include <csetjmp>
#include <cstdio>
#include <cstdlib>

// jxrlib (Microsoft / brion jpegxr packaging)
extern "C" {
#include "JXRGlue.h"
}
// JXRGlue.h defines min/max as macros (Windows-style) — breaks std::min/max.
#ifdef min
#undef min
#endif
#ifdef max
#undef max
#endif

#define LOG_TAG "HdrConvert"

// Lossless/high/mid/low share 4:4:4 sampling; JPEG itself is always lossy.
static int export_jpeg_quality(StillEncodeQuality quality) {
    return quality.jpeg();
}
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

// jxrlib JXRGlue.h defines min/max macros — avoid std::max/min after that include.
static inline float fmax3(float a, float b, float c) {
    float m = a > b ? a : b;
    return m > c ? m : c;
}

}  // namespace

// Shared with jxl_hdr thumbs (declared in hdr_encode.h). Uses local half→float.
float scan_scrgb_peak(const uint16_t* rgba, size_t pixel_count) {
    if (!rgba || pixel_count == 0) return 1.0f;

    auto half_f = [](uint16_t h) -> float {
        const uint32_t sign = (static_cast<uint32_t>(h) & 0x8000u) << 16;
        uint32_t exp = (h >> 10) & 0x1fu;
        uint32_t mant = h & 0x3ffu;
        uint32_t out;
        if (exp == 0) {
            if (mant == 0) {
                out = sign;
            } else {
                exp = 1;
                while ((mant & 0x400u) == 0) {
                    mant <<= 1;
                    exp--;
                }
                mant &= 0x3ffu;
                out = sign | ((127 - 15 + exp) << 23) | (mant << 13);
            }
        } else if (exp == 31) {
            out = sign | 0x7f800000u | (mant << 13);
        } else {
            out = sign | ((exp + (127 - 15)) << 23) | (mant << 13);
        }
        union {
            uint32_t u;
            float f;
        } v{out};
        return v.f;
    };
    auto mx3 = [](float a, float b, float c) {
        float m = a > b ? a : b;
        return m > c ? m : c;
    };

    constexpr double kPct = 0.9999;
    constexpr int kNitBins = 10001;
    std::vector<uint32_t> nit_counts(static_cast<size_t>(kNitBins), 0);
    int raw_max_nits = 0;
    uint64_t valid = 0;

    for (size_t i = 0; i < pixel_count; i++) {
        const float r = half_f(rgba[i * 4 + 0]);
        const float g = half_f(rgba[i * 4 + 1]);
        const float b = half_f(rgba[i * 4 + 2]);
        float m = mx3(r, g, b);
        if (!std::isfinite(m) || m <= 0.f) continue;
        valid++;
        float nits_f = m * kSdrWhiteNits;
        if (nits_f > kMaxNits) nits_f = kMaxNits;
        int nits = static_cast<int>(std::lround(nits_f));
        if (nits < 0) nits = 0;
        if (nits >= kNitBins) nits = kNitBins - 1;
        nit_counts[static_cast<size_t>(nits)]++;
        if (nits > raw_max_nits) raw_max_nits = nits;
    }
    if (valid == 0) return 1.0f;

    const uint64_t count_target =
        static_cast<uint64_t>(std::llround((1.0 - kPct) * static_cast<double>(valid)));
    const uint64_t need = count_target < 1 ? 1 : count_target;
    uint64_t count = 0;
    int maxcll_nits = raw_max_nits;
    for (int idx = raw_max_nits; idx >= 0; idx--) {
        count += nit_counts[static_cast<size_t>(idx)];
        if (count >= need) {
            maxcll_nits = idx;
            break;
        }
    }

    float peak = static_cast<float>(maxcll_nits) / kSdrWhiteNits;
    if (peak < 1.0f) peak = 1.0f;
    if (peak > kMaxLinear) peak = kMaxLinear;
    return peak;
}

namespace {

bool guid_eq(const PKPixelFormatGUID& a, const PKPixelFormatGUID& b) {
    return memcmp(&a, &b, sizeof(PKPixelFormatGUID)) == 0;
}

/**
 * JXR/WDP pixel families we expand to linear F16 RGBA.
 *
 * Microsoft default (no color context): integer → sRGB; half/float/fixed → scRGB.
 * With embedded color context, ICC takes priority (skcms after expand).
 *
 * HDR (linear scRGB, 1.0 ≈ paper white): half / float / 13.3 fixed-point.
 * SDR unsigned integer (sRGB-encoded by default): 8/16-bit RGB(A)/BGR(A)/gray + RGB101010.
 * Direct display of untagged linear scRGB keeps samples that already fit the panel
 * and rolls only the clipping tail into the top stop. Ultra HDR encode keeps the
 * original codes so the gain map can do that fit at display time.
 */
enum class JxrPix {
    RgbaF32,
    RgbaF32Prem,  // 128bppPRGBAFloat — must unpremultiply
    RgbaF16,
    Rgb101010,    // unsigned 10-bit; jxrlib R@20 G@10 B@0; default sRGB-encoded
    Fixed16,      // signed 13.3 fixed-point linear scRGB (HD Photo HDR)
    Bgr8,         // 24bppBGR / 32bppBGR (B,G,R[,X])
    Bgra8,        // 32bppBGRA
    Pbgra8,       // 32bppPBGRA (premultiplied)
    Rgb8,         // 24bppRGB
    Rgba8,        // 32bppRGBA / 32bppRGB (R,G,B[,A])
    Prgba8,       // 32bppPRGBA
    Rgb16,        // 48bppRGB (u16 gamma)
    Rgba16,       // 64bppRGBA / PRGBA (u16 gamma)
    Gray8,
    Gray16,
    Unsupported,
};

JxrPix classify_guid(const PKPixelFormatGUID& g) {
    // ── HDR linear (scRGB when untagged) ──────────────────────────────────
    if (guid_eq(g, GUID_PKPixelFormat128bppRGBAFloat)) return JxrPix::RgbaF32;
    if (guid_eq(g, GUID_PKPixelFormat128bppPRGBAFloat)) return JxrPix::RgbaF32Prem;
    if (guid_eq(g, GUID_PKPixelFormat128bppRGBFloat)) return JxrPix::RgbaF32;
    if (guid_eq(g, GUID_PKPixelFormat96bppRGBFloat)) return JxrPix::RgbaF32;
    if (guid_eq(g, GUID_PKPixelFormat64bppRGBAHalf)) return JxrPix::RgbaF16;
    if (guid_eq(g, GUID_PKPixelFormat64bppRGBHalf)) return JxrPix::RgbaF16;
    if (guid_eq(g, GUID_PKPixelFormat48bppRGBHalf)) return JxrPix::RgbaF16;
    if (guid_eq(g, GUID_PKPixelFormat48bppRGBFixedPoint)) return JxrPix::Fixed16;
    if (guid_eq(g, GUID_PKPixelFormat64bppRGBAFixedPoint)) return JxrPix::Fixed16;
    if (guid_eq(g, GUID_PKPixelFormat64bppRGBFixedPoint)) return JxrPix::Fixed16;
    // ── Unsigned integer (default sRGB-encoded; RGB101010 bit order per jxrlib PFC) ──
    if (guid_eq(g, GUID_PKPixelFormat32bppRGB101010)) return JxrPix::Rgb101010;
    if (guid_eq(g, GUID_PKPixelFormat24bppBGR)) return JxrPix::Bgr8;
    if (guid_eq(g, GUID_PKPixelFormat32bppBGR)) return JxrPix::Bgr8;
    if (guid_eq(g, GUID_PKPixelFormat32bppBGRA)) return JxrPix::Bgra8;
    if (guid_eq(g, GUID_PKPixelFormat32bppPBGRA)) return JxrPix::Pbgra8;
    if (guid_eq(g, GUID_PKPixelFormat24bppRGB)) return JxrPix::Rgb8;
    if (guid_eq(g, GUID_PKPixelFormat32bppRGB)) return JxrPix::Rgba8;
    if (guid_eq(g, GUID_PKPixelFormat32bppRGBA)) return JxrPix::Rgba8;
    if (guid_eq(g, GUID_PKPixelFormat32bppPRGBA)) return JxrPix::Prgba8;
    if (guid_eq(g, GUID_PKPixelFormat48bppRGB)) return JxrPix::Rgb16;
    if (guid_eq(g, GUID_PKPixelFormat64bppRGBA)) return JxrPix::Rgba16;
    if (guid_eq(g, GUID_PKPixelFormat64bppPRGBA)) return JxrPix::Rgba16;
    if (guid_eq(g, GUID_PKPixelFormat8bppGray)) return JxrPix::Gray8;
    if (guid_eq(g, GUID_PKPixelFormat16bppGray)) return JxrPix::Gray16;
    return JxrPix::Unsupported;
}

/**
 * Apply embedded JXR color context with its **full** ICC (TRC + matrix).
 *
 * WIC: pixel format does not define color space; color context takes priority.
 * Callers must expand numeric samples as **encoded** in the ICC (no default
 * sRGB EOTF / scRGB linear assumption). Do not strip TRC based on float vs int.
 *
 * Output is linear BT.2020 F16 (1.0 ≈ paper white).
 */
template<class Sample>
bool apply_jxr_color_context(std::vector<Sample>& rgba, size_t npx, const uint8_t* icc,
                             size_t icc_len) {
    const bool preserve_extended = export_pixels_preserve_scrgb();
    if (!icc || icc_len < 128 || npx == 0) return false;
    skcms_ICCProfile src{};
    if (!skcms_Parse(icc, icc_len, &src)) {
        ALOGI("JXR ICC present (%zu B) but skcms_Parse failed", icc_len);
        return false;
    }
    skcms_ICCProfile dst{};
    if (!make_linear_bt2020_profile(&dst)) {
        ALOGI("JXR ICC: linear BT.2020 dest not usable");
        return false;
    }
    // Export transforms floats in place; legacy display callers retain half.
    // The float path preserves signed and extended-range color values.
    if (!skcms_Transform(rgba.data(), working_format<Sample>(), skcms_AlphaFormat_Unpremul, &src,
                         rgba.data(), working_format<Sample>(), skcms_AlphaFormat_Unpremul, &dst,
                         npx)) {
        ALOGI("JXR ICC skcms_Transform failed");
        return false;
    }
    for (size_t i = 0; i < npx; i++) {
        auto clamp01p = [&](float v) { return sanitize_working<Sample>(v, preserve_extended); };
        rgba[i * 4 + 0] = store_working<Sample>(clamp01p(read_working(rgba[i * 4 + 0])));
        rgba[i * 4 + 1] = store_working<Sample>(clamp01p(read_working(rgba[i * 4 + 1])));
        rgba[i * 4 + 2] = store_working<Sample>(clamp01p(read_working(rgba[i * 4 + 2])));
        float a = read_working(rgba[i * 4 + 3]);
        if (!std::isfinite(a) || a < 0.f) a = 0.f;
        if (a > 1.f) a = 1.f;
        rgba[i * 4 + 3] = store_working<Sample>(a);
    }
    ALOGI("JXR ICC applied via skcms (%zu B, full TRC)", icc_len);
    return true;
}

/**
 * Straight-alpha → composite on black, force opaque.
 * JPEG / libultrahdr read only RGB and ignore A; transparent edges otherwise show
 * pre-composite colors. Matches JXL path.
 */
template<class Sample>
void composite_straight_alpha_on_black(std::vector<Sample>& rgba, size_t npx) {
    for (size_t i = 0; i < npx; i++) {
        float a = read_working(rgba[i * 4 + 3]);
        if (!std::isfinite(a) || a < 0.f) a = 0.f;
        if (a > 1.f) a = 1.f;
        if (a >= 1.f) {
            rgba[i * 4 + 3] = store_working<Sample>(1.f);
            continue;
        }
        float r = read_working(rgba[i * 4 + 0]);
        float g = read_working(rgba[i * 4 + 1]);
        float b = read_working(rgba[i * 4 + 2]);
        if (!std::isfinite(r) || r < 0.f) r = 0.f;
        if (!std::isfinite(g) || g < 0.f) g = 0.f;
        if (!std::isfinite(b) || b < 0.f) b = 0.f;
        r *= a;
        g *= a;
        b *= a;
        if (r > kMaxLinear) r = kMaxLinear;
        if (g > kMaxLinear) g = kMaxLinear;
        if (b > kMaxLinear) b = kMaxLinear;
        rgba[i * 4 + 0] = store_working<Sample>(r);
        rgba[i * 4 + 1] = store_working<Sample>(g);
        rgba[i * 4 + 2] = store_working<Sample>(b);
        rgba[i * 4 + 3] = store_working<Sample>(1.f);
    }
}

/** Log GUID for Unsupported diagnostics (family last byte is often enough). */
void log_unsupported_guid(const PKPixelFormatGUID& g) {
    const auto* b = reinterpret_cast<const uint8_t*>(&g);
    ALOGE("Unsupported JXR pixel format GUID "
          "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x "
          "(last=0x%02x)",
          b[3], b[2], b[1], b[0], b[5], b[4], b[7], b[6], b[8], b[9], b[10], b[11], b[12],
          b[13], b[14], b[15], b[15]);
}

/** sRGB-encoded channel [0,1] → linear F16. */
inline uint16_t enc_to_lin_half(float enc) {
    return float_to_half(srgb_eotf(enc));
}

/** HD Photo 13.3 signed fixed-point: 1.0 linear = 0x2000 (8192). */
inline float fixed13_3_to_float(int16_t v) {
    return static_cast<float>(v) * (1.0f / 8192.0f);
}

/**
 * Configure decoder in the given native pixel format, optionally at thumbnail scale.
 * Ported from branch `hdr` jxr_hdr.c — never force half→float via jxrlib Convert
 * (that path produces vertical stripe garbage).
 */
bool setup_full_frame(PKImageDecode* dec, PKPixelFormatGUID* fmt, unsigned max_edge = 0) {
    PKPixelInfo pi{};
    pi.pGUIDPixFmt = fmt;
    if (PixelFormatLookup(&pi, LOOKUP_FORWARD) != WMP_errSuccess) return false;

    if (!!(pi.grBit & PK_pixfmtHasAlpha)) {
        dec->WMP.wmiSCP.uAlphaMode = 2; /* image + alpha */
    } else {
        dec->WMP.wmiSCP.uAlphaMode = 0;
    }

    dec->WMP.wmiI.cfColorFormat = pi.cfColorFormat;
    dec->WMP.wmiI.bdBitDepth = pi.bdBitDepth;
    dec->WMP.wmiI.cBitsPerUnit = pi.cbitUnit;
    dec->WMP.wmiI.bRGB = !(pi.grBit & PK_pixfmtBGR);

    // jxrlib supports power-of-two transform-domain reduction. Pick the largest
    // reduction that still supplies at least the requested edge, then let the
    // existing linear resampler finish the fit. Copy_WMP divides a 16-line
    // macroblock by this scale, so never request a scale greater than 16.
    const size_t width = dec->WMP.wmiI.cWidth;
    const size_t height = dec->WMP.wmiI.cHeight;
    const size_t long_edge = std::max(width, height);
    unsigned scale = 1;
    while (max_edge > 0 && scale < 16 &&
           (long_edge + scale * 2 - 1) / (scale * 2) >= max_edge &&
           // Both axes must shrink at each step: jxrlib infers one scale
           // from the requested dimensions, including on very thin images.
           (width + scale * 2 - 1) / (scale * 2) < (width + scale - 1) / scale &&
           (height + scale * 2 - 1) / (scale * 2) < (height + scale - 1) / scale) {
        scale *= 2;
    }
    dec->WMP.wmiI.cThumbnailWidth = (width + scale - 1) / scale;
    dec->WMP.wmiI.cThumbnailHeight = (height + scale - 1) / scale;
    // The decoder honors this only on frequency-organized streams, where the
    // discarded refinement bits cannot contribute useful thumbnail detail.
    dec->WMP.wmiI.bSkipFlexbits = scale > 1 ? TRUE : FALSE;
    dec->WMP.wmiI.cROILeftX = 0;
    dec->WMP.wmiI.cROITopY = 0;
    dec->WMP.wmiI.cROIWidth = dec->WMP.wmiI.cThumbnailWidth;
    dec->WMP.wmiI.cROIHeight = dec->WMP.wmiI.cThumbnailHeight;
    dec->WMP.wmiI.oOrientation = O_NONE;
    dec->WMP.wmiI.cPostProcStrength = 0;
    return true;
}

/**
 * Decode JXR from an in-memory buffer (no temp file).
 * Same approach as branch `hdr` HdrJxr: CreateStreamFromMemory + native pixel format.
 * Input can be backed by a Java byte array or a read-only mapped file.
 *
 * @param composite_alpha_on_black true for JPEG/UHDR (no alpha plane) — flatten
 *   straight alpha onto black. false for direct Bitmap display — keep A.
 */
template<class Sample>
bool decode_jxr_from_memory(const uint8_t* data, size_t len, std::vector<Sample>& out_rgba,
                            unsigned& w, unsigned& h, bool composite_alpha_on_black = true,
                            bool* out_untagged_linear = nullptr, uhdr_color_gamut_t* out_cg = nullptr,
                            unsigned thumbnail_edge = 0, int* out_source_depth = nullptr,
                            int* out_native_kind = nullptr, bool scrgb_only = false, bool half_only = false) {
    if (out_native_kind) *out_native_kind = 0;
    if (out_untagged_linear) *out_untagged_linear = false;
    if (out_cg) *out_cg = UHDR_CG_BT_709;
    if (!data || len == 0) return false;

    PKFactory* factory = nullptr;
    PKCodecFactory* codecFactory = nullptr;
    struct WMPStream* stream = nullptr;
    PKImageDecode* decoder = nullptr;
    bool ok = false;

    auto release_all = [&]() {
        if (decoder) {
            decoder->Release(&decoder);
            decoder = nullptr;
        }
        if (stream) {
            stream->Close(&stream);
            stream = nullptr;
        }
        if (codecFactory) {
            codecFactory->Release(&codecFactory);
            codecFactory = nullptr;
        }
        if (factory) {
            factory->Release(&factory);
            factory = nullptr;
        }
    };

    ERR err = PKCreateFactory(&factory, PK_SDK_VERSION);
    if (Failed(err) || !factory) {
        ALOGE("PKCreateFactory failed: %d", err);
        return false;
    }
    err = PKCreateCodecFactory(&codecFactory, WMP_SDK_VERSION);
    if (Failed(err) || !codecFactory) {
        ALOGE("PKCreateCodecFactory failed: %d", err);
        release_all();
        return false;
    }
    err = factory->CreateStreamFromMemory(&stream, const_cast<uint8_t*>(data), len);
    if (Failed(err) || !stream) {
        ALOGE("CreateStreamFromMemory failed: %d", err);
        release_all();
        return false;
    }
    err = PKImageDecode_Create_WMP(&decoder);
    if (Failed(err) || !decoder) {
        ALOGE("PKImageDecode_Create_WMP failed: %d", err);
        release_all();
        return false;
    }
    err = decoder->Initialize(decoder, stream);
    if (Failed(err)) {
        ALOGE("decoder Initialize failed: %d", err);
        release_all();
        return false;
    }
    /* Stream owned by decoder after Initialize (hdr branch). */
    decoder->fStreamOwner = 1;
    stream = nullptr;

    I32 width = 0, height = 0;
    err = decoder->GetSize(decoder, &width, &height);
    if (Failed(err) || width <= 0 || height <= 0 || width > 16384 || height > 16384 || (std::is_same_v<Sample, float> && uint64_t(width)*height>80000000)) {
        ALOGE("GetSize failed/out of range: %d %dx%d", err, (int)width, (int)height);
        release_all();
        return false;
    }

    PKPixelFormatGUID guid{};
    err = decoder->GetPixelFormat(decoder, &guid);
    if (Failed(err)) {
        ALOGE("GetPixelFormat failed: %d", err);
        release_all();
        return false;
    }
    JxrPix pix = classify_guid(guid);
    if (out_source_depth) {
        switch (pix) {
            case JxrPix::RgbaF32: case JxrPix::RgbaF32Prem: *out_source_depth = 32; break;
            case JxrPix::RgbaF16: case JxrPix::Fixed16: case JxrPix::Rgb16:
            case JxrPix::Rgba16: case JxrPix::Gray16: *out_source_depth = 16; break;
            case JxrPix::Rgb101010: *out_source_depth = 10; break;
            case JxrPix::Unsupported: *out_source_depth = 0; break;
            default: *out_source_depth = 8; break;
        }
    }
    if (pix == JxrPix::Unsupported) {
        log_unsupported_guid(guid);
        release_all();
        return false;
    }

    // Embedded color context (ICC) takes priority over pixel-format defaults (WIC).
    std::vector<uint8_t> color_ctx;
    {
        U32 cb = 0;
        ERR cc = decoder->GetColorContext(decoder, nullptr, &cb);
        if (!Failed(cc) && cb > 0 && cb < (16u * 1024u * 1024u)) {
            color_ctx.resize(cb);
            cc = decoder->GetColorContext(decoder, color_ctx.data(), &cb);
            if (Failed(cc) || cb == 0) {
                color_ctx.clear();
            } else {
                color_ctx.resize(cb);
            }
        }
    }
    // WIC: valid color context wins over integer→sRGB / float→scRGB inference.
    // Any parseable ICC (including ≈sRGB) is applied with its full TRC — do not
    // assume float storage is linear when a context is present.
    bool have_valid_icc = false;
    if (!color_ctx.empty()) {
        skcms_ICCProfile probe{};
        have_valid_icc = skcms_Parse(color_ctx.data(), color_ctx.size(), &probe);
        if (!have_valid_icc) {
            ALOGI("JXR color context %zu B unparsable — Microsoft default inference",
                  color_ctx.size());
        }
    }
    const int native_kind = have_valid_icc ? 0 : pix == JxrPix::RgbaF16 ? 1 :
        pix == JxrPix::RgbaF32 ? 2 : pix == JxrPix::Fixed16 ? 3 : 0;
    if (out_native_kind) *out_native_kind = native_kind;
    if (scrgb_only && (!native_kind || uint64_t(width) * height > 80000000 ||
                       (half_only && native_kind != 1))) {
        // Reject from headers, before allocating or decoding a pixel plane.
        release_all();
        return false;
    }
    // Expand numeric samples as encoded for skcms; without ICC use default TF.
    const bool expand_as_encoded = have_valid_icc;

    /* Decode in native format — no jxrlib format conversion (half→float Convert
     * produces vertical stripe garbage). Integer SDR expands below with sRGB EOTF. */
    if (!setup_full_frame(decoder, &guid, thumbnail_edge)) {
        ALOGE("setup_full_frame failed");
        release_all();
        return false;
    }

    w = static_cast<unsigned>(decoder->WMP.wmiI.cROIWidth);
    h = static_cast<unsigned>(decoder->WMP.wmiI.cROIHeight);
    if (w == 0 || h == 0) {
        w = static_cast<unsigned>(width);
        h = static_cast<unsigned>(height);
    }

    const bool rgb_half = guid_eq(guid, GUID_PKPixelFormat64bppRGBHalf) ||
        guid_eq(guid, GUID_PKPixelFormat48bppRGBHalf);
    const bool rgba_half = guid_eq(guid, GUID_PKPixelFormat64bppRGBAHalf);
    const bool rgb_float = guid_eq(guid, GUID_PKPixelFormat128bppRGBFloat) ||
        guid_eq(guid, GUID_PKPixelFormat96bppRGBFloat);
    const bool rgba_float = guid_eq(guid, GUID_PKPixelFormat128bppRGBAFloat) ||
        guid_eq(guid, GUID_PKPixelFormat128bppPRGBAFloat);
    const bool rgba_float_prem = guid_eq(guid, GUID_PKPixelFormat128bppPRGBAFloat);
    const bool fixed_has_a = guid_eq(guid, GUID_PKPixelFormat64bppRGBAFixedPoint);
    const bool rgba16_has_a = guid_eq(guid, GUID_PKPixelFormat64bppRGBA) ||
        guid_eq(guid, GUID_PKPixelFormat64bppPRGBA);
    const bool rgba16_prem = guid_eq(guid, GUID_PKPixelFormat64bppPRGBA);
    const bool rgba8_has_a = guid_eq(guid, GUID_PKPixelFormat32bppRGBA) ||
        guid_eq(guid, GUID_PKPixelFormat32bppPRGBA);

    PKPixelInfo pi{};
    pi.pGUIDPixFmt = &guid;
    if (PixelFormatLookup(&pi, LOOKUP_FORWARD) != WMP_errSuccess || pi.cbitUnit == 0 ||
        (pi.cbitUnit % 8) != 0) {
        ALOGE("bad cbitUnit");
        release_all();
        return false;
    }
    const U32 bytes_per_pixel = pi.cbitUnit / 8u;
    const size_t stride = static_cast<size_t>(w) * static_cast<size_t>(bytes_per_pixel);
    const size_t buf_size = stride * static_cast<size_t>(h);
    std::vector<uint8_t> raw(buf_size);

    PKRect rect{};
    rect.X = 0;
    rect.Y = 0;
    rect.Width = static_cast<I32>(w);
    rect.Height = static_cast<I32>(h);
    err = decoder->Copy(decoder, &rect, raw.data(), static_cast<U32>(stride));
    if (Failed(err)) {
        ALOGE("Copy failed: %d", err);
        release_all();
        return false;
    }

    out_rgba.resize(static_cast<size_t>(w) * h * 4);
    const size_t src_bpp = bytes_per_pixel;
    const size_t npx = static_cast<size_t>(w) * h;

    auto store_lin = [&](size_t i, float r, float g, float b, float a) {
        out_rgba[i * 4 + 0] = store_working<Sample>(r);
        out_rgba[i * 4 + 1] = store_working<Sample>(g);
        out_rgba[i * 4 + 2] = store_working<Sample>(b);
        out_rgba[i * 4 + 3] = store_working<Sample>(a);
    };
    auto store_enc_rgb = [&](size_t i, float er, float eg, float eb, float ea) {
        if (expand_as_encoded) {
            // Keep encoded; skcms applies ICC TRC + matrix → linear BT.2020.
            store_lin(i, er, eg, eb, ea);
        } else {
            out_rgba[i * 4 + 0] = store_working<Sample>(srgb_eotf(er));
            out_rgba[i * 4 + 1] = store_working<Sample>(srgb_eotf(eg));
            out_rgba[i * 4 + 2] = store_working<Sample>(srgb_eotf(eb));
            out_rgba[i * 4 + 3] = store_working<Sample>(ea);
        }
    };

    if (rgba_half || rgb_half) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint16_t* p =
                    reinterpret_cast<const uint16_t*>(row + static_cast<size_t>(x) * src_bpp);
                const size_t i = static_cast<size_t>(y) * w + x;
                out_rgba[i * 4 + 0] = store_working<Sample>(half_to_float(p[0]));
                out_rgba[i * 4 + 1] = store_working<Sample>(half_to_float(p[1]));
                out_rgba[i * 4 + 2] = store_working<Sample>(half_to_float(p[2]));
                out_rgba[i * 4 + 3] = store_working<Sample>(rgba_half ? half_to_float(p[3]) : 1.0f);
            }
        }
        ok = true;
    } else if (rgba_float || rgb_float) {
        const bool has_a = rgba_float;
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const float* p =
                    reinterpret_cast<const float*>(row + static_cast<size_t>(x) * src_bpp);
                const size_t i = static_cast<size_t>(y) * w + x;
                float r = p[0], g = p[1], b = p[2];
                float a = has_a ? p[3] : 1.0f;
                if (rgba_float_prem) {
                    if (a > 1e-6f) {
                        r /= a;
                        g /= a;
                        b /= a;
                    } else {
                        r = g = b = 0.f;
                    }
                }
                store_lin(i, r, g, b, a);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Rgb101010) {
        // jxrlib RGB101010_RGB48: R = (v>>20)&0x3FF, G = (v>>10)&0x3FF, B = v&0x3FF.
        // Unsigned integer → sRGB-encoded by Microsoft default (not linear scRGB).
        for (size_t i = 0; i < npx; i++) {
            uint32_t p;
            memcpy(&p, raw.data() + i * 4, 4);
            const float r = static_cast<float>((p >> 20) & 0x3ff) / 1023.0f;
            const float g = static_cast<float>((p >> 10) & 0x3ff) / 1023.0f;
            const float b = static_cast<float>((p >> 0) & 0x3ff) / 1023.0f;
            store_enc_rgb(i, r, g, b, 1.0f);
        }
        ok = true;
    } else if (pix == JxrPix::Fixed16) {
        // Linear scRGB 13.3 fixed-point (HD Photo HDR).
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const int16_t* p =
                    reinterpret_cast<const int16_t*>(row + static_cast<size_t>(x) * src_bpp);
                const size_t i = static_cast<size_t>(y) * w + x;
                store_lin(i, fixed13_3_to_float(p[0]), fixed13_3_to_float(p[1]),
                          fixed13_3_to_float(p[2]),
                          fixed_has_a ? fixed13_3_to_float(p[3]) : 1.0f);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Bgr8) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint8_t* p = row + static_cast<size_t>(x) * src_bpp;
                const size_t i = static_cast<size_t>(y) * w + x;
                store_enc_rgb(i, p[2] / 255.f, p[1] / 255.f, p[0] / 255.f, 1.0f);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Bgra8 || pix == JxrPix::Pbgra8) {
        const bool prem = (pix == JxrPix::Pbgra8);
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint8_t* p = row + static_cast<size_t>(x) * src_bpp;
                const size_t i = static_cast<size_t>(y) * w + x;
                float a = p[3] / 255.f;
                float b = p[0] / 255.f, g = p[1] / 255.f, r = p[2] / 255.f;
                if (prem && a > 1e-6f) {
                    r /= a;
                    g /= a;
                    b /= a;
                } else if (prem && a <= 1e-6f) {
                    r = g = b = 0.f;
                }
                store_enc_rgb(i, r, g, b, a);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Rgb8) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint8_t* p = row + static_cast<size_t>(x) * src_bpp;
                const size_t i = static_cast<size_t>(y) * w + x;
                store_enc_rgb(i, p[0] / 255.f, p[1] / 255.f, p[2] / 255.f, 1.0f);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Rgba8 || pix == JxrPix::Prgba8) {
        const bool prem = (pix == JxrPix::Prgba8);
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint8_t* p = row + static_cast<size_t>(x) * src_bpp;
                const size_t i = static_cast<size_t>(y) * w + x;
                float r = p[0] / 255.f, g = p[1] / 255.f, b = p[2] / 255.f;
                float a = rgba8_has_a || prem ? p[3] / 255.f : 1.0f;
                if (prem && a > 1e-6f) {
                    r /= a;
                    g /= a;
                    b /= a;
                } else if (prem && a <= 1e-6f) {
                    r = g = b = 0.f;
                }
                store_enc_rgb(i, r, g, b, a);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Rgb16) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint16_t* p =
                    reinterpret_cast<const uint16_t*>(row + static_cast<size_t>(x) * src_bpp);
                const size_t i = static_cast<size_t>(y) * w + x;
                store_enc_rgb(i, p[0] / 65535.f, p[1] / 65535.f, p[2] / 65535.f, 1.0f);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Rgba16) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint16_t* p =
                    reinterpret_cast<const uint16_t*>(row + static_cast<size_t>(x) * src_bpp);
                const size_t i = static_cast<size_t>(y) * w + x;
                float r = p[0] / 65535.f, g = p[1] / 65535.f, b = p[2] / 65535.f;
                float a = rgba16_has_a ? p[3] / 65535.f : 1.0f;
                if (rgba16_prem && a > 1e-6f) {
                    r /= a;
                    g /= a;
                    b /= a;
                } else if (rgba16_prem && a <= 1e-6f) {
                    r = g = b = 0.f;
                }
                store_enc_rgb(i, r, g, b, a);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Gray8) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const float yv = row[static_cast<size_t>(x) * src_bpp] / 255.f;
                store_enc_rgb(static_cast<size_t>(y) * w + x, yv, yv, yv, 1.0f);
            }
        }
        ok = true;
    } else if (pix == JxrPix::Gray16) {
        for (unsigned y = 0; y < h; y++) {
            const uint8_t* row = raw.data() + static_cast<size_t>(y) * stride;
            for (unsigned x = 0; x < w; x++) {
                const uint16_t* p =
                    reinterpret_cast<const uint16_t*>(row + static_cast<size_t>(x) * src_bpp);
                const float yv = p[0] / 65535.f;
                store_enc_rgb(static_cast<size_t>(y) * w + x, yv, yv, yv, 1.0f);
            }
        }
        ok = true;
    } else {
        ALOGE("Unhandled JXR expand path");
    }

    release_all();
    if (!ok) return false;

    // Honor embedded ICC after expand (color context > pixel-format inference).
    if (have_valid_icc) {
        // Samples are still encoded in the ICC; apply full TRC + matrix.
        if (!apply_jxr_color_context(out_rgba, npx, color_ctx.data(), color_ctx.size())) {
            ALOGE("JXR ICC transform failed");
            return false;
        }
        if (out_cg) *out_cg = UHDR_CG_BT_2100;
    }
    // JPEG/UHDR have no alpha plane — flatten only when the caller will encode
    // to those formats. Direct display keeps straight alpha for transparency.
    if (composite_alpha_on_black) {
        composite_straight_alpha_on_black(out_rgba, npx);
    }
    if (out_untagged_linear) {
        // Half, float, and 13.3 fixed are linear scRGB when no color context won.
        // Integer formats are sRGB-encoded. An ICC transform already produced linear
        // BT.2020, so those frames must not be fitted again.
        const bool linear_storage = rgba_half || rgb_half || rgba_float || rgb_float ||
            pix == JxrPix::Fixed16;
        *out_untagged_linear = linear_storage && !have_valid_icc;
    }
    return true;
}

/**
 * Untagged linear scRGB uses 1.0 = 80 nits. Our shared linear working space uses 1.0 = 203 nits,
 * so leaving the codes unchanged lifts midtones against a reference monitor.
 * Scale RGB only. Alpha stays. Integer sRGB and ICC frames must not come here.
 */
template<class Sample>
void rebase_untagged_scrgb(std::vector<Sample>& rgba, unsigned w, unsigned h, bool to_bt2020 = false) {
    constexpr float kScRgbWhiteNits = 80.f;
    const float scale = kScRgbWhiteNits / kSdrWhiteNits;
    const size_t npx = static_cast<size_t>(w) * h;
    if (w == 0 || h == 0 || rgba.size() < npx * 4) return;
    hdr_parallel_pixels(npx, to_bt2020 ? hdr_pixel_jobs(npx) : 1, [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; i++) {
            float r = read_working(rgba[i * 4 + 0]);
            float g = read_working(rgba[i * 4 + 1]);
            float b = read_working(rgba[i * 4 + 2]);
            if (to_bt2020) {
                // Linear BT.709/scRGB D65 -> BT.2020 D65. Keep signed channels
                // through the matrix: negative scRGB values can represent WCG.
                // Fold the white-reference scale into this pass; alpha is unchanged.
                if (!std::isfinite(r)) r = 0.f;
                if (!std::isfinite(g)) g = 0.f;
                if (!std::isfinite(b)) b = 0.f;
                linear_bt709_to_bt2020(r, g, b);
            }
            rgba[i * 4 + 0] = store_working<Sample>(r * scale);
            rgba[i * 4 + 1] = store_working<Sample>(g * scale);
            rgba[i * 4 + 2] = store_working<Sample>(b * scale);
        }
    });
    ALOGI("JXR scRGB rebase 80/203 %ux%u bt2020=%d", w, h, to_bt2020);
}

// Path helper: load whole file into memory then decode (no jxrlib file I/O).
// Path convert is always UHDR/JPEG → composite alpha.
bool decode_jxr_to_rgba_f16(const char* path, std::vector<uint16_t>& out_rgba, unsigned& w,
                            unsigned& h, uhdr_color_gamut_t* out_cg) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) {
        ALOGE("open JXR failed: %s", path);
        return false;
    }
    const auto sz = in.tellg();
    if (sz <= 0) return false;
    in.seekg(0, std::ios::beg);
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    if (!in.read(reinterpret_cast<char*>(buf.data()), sz)) {
        ALOGE("read JXR failed: %s", path);
        return false;
    }
    bool untagged_linear = false;
    if (!decode_jxr_from_memory(buf.data(), buf.size(), out_rgba, w, h,
                                /*composite_alpha_on_black=*/true, &untagged_linear, out_cg)) return false;
    if (untagged_linear) rebase_untagged_scrgb(out_rgba, w, h);
    return true;
}

}  // namespace

static bool write_file(const char* path, const void* data, size_t size) {
    std::ofstream out(path, std::ios::binary);
    if (!out) return false;
    out.write(static_cast<const char*>(data), static_cast<std::streamsize>(size));
    return static_cast<bool>(out);
}

namespace {

struct JpegErr {
    jpeg_error_mgr pub;
    jmp_buf jump;
};

// Owned by the caller, including across libjpeg's setjmp error path.
struct JpegMemory {
    unsigned char* data = nullptr;
    unsigned long size = 0;
    ~JpegMemory() { std::free(data); }
};

void write_export_exif(j_compress_ptr encoder, const StillEncodeQuality& quality) {
    if (!quality.exif_size) return;
    std::vector<uint8_t> payload{'E', 'x', 'i', 'f', 0, 0};
    payload.insert(payload.end(), quality.exif, quality.exif + quality.exif_size);
    jpeg_write_marker(encoder, JPEG_APP0 + 1, payload.data(), static_cast<unsigned>(payload.size()));
}

int encode_srgb_jpeg_u8(unsigned w, unsigned h, const uint8_t* rgba, const char* out_path,
                        uhdr_color_gamut_t cg, StillEncodeQuality quality = 1, JpegMemory* memory = nullptr);


void jpeg_err_exit(j_common_ptr cinfo) {
    auto* e = reinterpret_cast<JpegErr*>(cinfo->err);
    char buf[JMSG_LENGTH_MAX];
    (*cinfo->err->format_message)(cinfo, buf);
    ALOGE("libjpeg: %s", buf);
    longjmp(e->jump, 1);
}

/**
 * Pure SDR → baseline JPEG (no gain map). Avoids libultrahdr epsilon-bump of
 * max_content_boost when min==max (≈1.07), which made tools show ratio ≠ 1.0.
 *
 * Color policy:
 * - Keep the pixel primaries (BT.709, Display P3, or BT.2020).
 * - Encode with the sRGB curve and embed the matching ICC (APP2).
 * - If that ICC cannot be built, rematrix to BT.709 and embed an sRGB profile.
 *
 * Quality from the selected preset, 4:4:4 chroma (no 4:2:0 color blur on 4K stills).
 */
int encode_baseline_sdr_jpeg(unsigned w, unsigned h, const uint16_t* rgba, const char* out_path,
                             uhdr_color_gamut_t cg, StillEncodeQuality quality = 1) {
    if (!rgba || !out_path || w == 0 || h == 0) return -30;
    const size_t pixels = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<uint8_t> rgb(pixels * 3);
    if (cg != UHDR_CG_BT_709 && cg != UHDR_CG_DISPLAY_P3 && cg != UHDR_CG_BT_2100) {
        cg = UHDR_CG_BT_709;
    }
    const auto& srgb_codes = half_srgb_u8_table();
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; ++i) {
            float alpha=half_to_float(rgba[i*4+3]);if(!std::isfinite(alpha))alpha=0.f;
            alpha=std::clamp(alpha,0.f,1.f);
            for(unsigned c=0;c<3;++c)rgb[i*3+c]=alpha==1.f?srgb_codes[rgba[i*4+c]]:
                linear_to_srgb_u8(half_to_float(rgba[i*4+c])*alpha);
        }
    });

    FILE* fp = fopen(out_path, "wb");
    if (!fp) {
        ALOGE("fopen baseline JPEG failed: %s", out_path);
        return -31;
    }

    // APP2 payload includes the ICC_PROFILE identifier. The curve is sRGB;
    // the profile primaries match the samples.
    std::shared_ptr<ultrahdr::DataStruct> icc =
        ultrahdr::IccHelper::writeIccProfile(UHDR_CT_SRGB, cg);
    if ((!icc || !icc->getData() || icc->getLength() == 0) && cg != UHDR_CG_BT_709) {
        ALOGE("ICC build failed for cg=%d — rematrix to BT.709", (int)cg);
        icc.reset();
        for (size_t i = 0; i < pixels; i++) {
            float r = half_to_float(rgba[i * 4 + 0]);
            float g = half_to_float(rgba[i * 4 + 1]);
            float b = half_to_float(rgba[i * 4 + 2]);
            float alpha=half_to_float(rgba[i*4+3]);if(!std::isfinite(alpha))alpha=0.f;
            alpha=std::clamp(alpha,0.f,1.f);r*=alpha;g*=alpha;b*=alpha;
            if (cg == UHDR_CG_DISPLAY_P3) {
                linear_p3_to_bt709(r, g, b);
            } else {
                linear_bt2020_to_bt709(r, g, b);
            }
            if (!std::isfinite(r) || r < 0.f) r = 0.f;
            if (!std::isfinite(g) || g < 0.f) g = 0.f;
            if (!std::isfinite(b) || b < 0.f) b = 0.f;
            rgb[i * 3 + 0] = linear_to_srgb_u8(r);
            rgb[i * 3 + 1] = linear_to_srgb_u8(g);
            rgb[i * 3 + 2] = linear_to_srgb_u8(b);
        }
        icc = ultrahdr::IccHelper::writeIccProfile(UHDR_CT_SRGB, UHDR_CG_BT_709);
    }

    jpeg_compress_struct cinfo{};
    JpegErr jerr{};
    cinfo.err = jpeg_std_error(&jerr.pub);
    jerr.pub.error_exit = jpeg_err_exit;
    if (setjmp(jerr.jump)) {
        jpeg_destroy_compress(&cinfo);
        fclose(fp);
        return -32;
    }
    jpeg_create_compress(&cinfo);
    jpeg_stdio_dest(&cinfo, fp);
    cinfo.image_width = w;
    cinfo.image_height = h;
    cinfo.input_components = 3;
    cinfo.in_color_space = JCS_RGB;
    jpeg_set_defaults(&cinfo);
    jpeg_set_quality(&cinfo, export_jpeg_quality(quality), TRUE);
    cinfo.optimize_coding = TRUE;
    // All export quality presets preserve 4:4:4 color edges.
    cinfo.comp_info[0].h_samp_factor = 1;
    cinfo.comp_info[0].v_samp_factor = 1;
    cinfo.comp_info[1].h_samp_factor = 1;
    cinfo.comp_info[1].v_samp_factor = 1;
    cinfo.comp_info[2].h_samp_factor = 1;
    cinfo.comp_info[2].v_samp_factor = 1;
    jpeg_start_compress(&cinfo, TRUE);
    write_export_exif(&cinfo, quality);
    if (icc && icc->getData() && icc->getLength() > 0) {
        // Same as libultrahdr JpegEncoderHelper: APP2 + ICC_PROFILE payload.
        const auto len = static_cast<unsigned int>(icc->getLength());
        if (len <= 65533u) {
            jpeg_write_marker(&cinfo, JPEG_APP0 + 2, static_cast<const JOCTET*>(icc->getData()),
                              len);
        } else {
            ALOGE("P3 ICC too large for single APP2 (%u) — writing without ICC", len);
        }
    }
    while (cinfo.next_scanline < cinfo.image_height) {
        JSAMPROW row = rgb.data() + static_cast<size_t>(cinfo.next_scanline) * w * 3;
        jpeg_write_scanlines(&cinfo, &row, 1);
    }
    jpeg_finish_compress(&cinfo);
    jpeg_destroy_compress(&cinfo);
    fclose(fp);
    ALOGI("Wrote baseline SDR JPEG %ux%u cg=%d p3_icc=%d → %s", w, h, (int)cg,
          (icc && icc->getData() && icc->getLength() > 0) ? 1 : 0, out_path);
    return 0;
}

}  // namespace

static void clamp_export_f16(uint16_t* rgba, size_t pixels, int gamut) {
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; ++i) {
            float r = half_to_float(rgba[i * 4]);
            float g = half_to_float(rgba[i * 4 + 1]);
            float b = half_to_float(rgba[i * 4 + 2]);
            clamp_linear_rgb_to_bt709(r, g, b, gamut);
            rgba[i * 4] = float_to_half(r);
            rgba[i * 4 + 1] = float_to_half(g);
            rgba[i * 4 + 2] = float_to_half(b);
        }
    });
}

static void clamp_export_f32(float* rgba, size_t pixels, int gamut) {
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; ++i)
            clamp_linear_rgb_to_bt709(rgba[i * 4], rgba[i * 4 + 1], rgba[i * 4 + 2], gamut);
    });
}

static void clamp_export_srgb8(uint8_t* rgba, size_t pixels, int gamut) {
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; ++i) {
            float r = srgb_eotf(rgba[i * 4] / 255.f);
            float g = srgb_eotf(rgba[i * 4 + 1] / 255.f);
            float b = srgb_eotf(rgba[i * 4 + 2] / 255.f);
            clamp_linear_rgb_to_bt709(r, g, b, gamut);
            rgba[i * 4] = linear_to_srgb_u8(r);
            rgba[i * 4 + 1] = linear_to_srgb_u8(g);
            rgba[i * 4 + 2] = linear_to_srgb_u8(b);
        }
    });
}

static void clamp_export_srgb16(uint16_t* rgba, size_t pixels, int gamut) {
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; ++i) {
            float r = srgb_eotf(rgba[i * 4] / 65535.f);
            float g = srgb_eotf(rgba[i * 4 + 1] / 65535.f);
            float b = srgb_eotf(rgba[i * 4 + 2] / 65535.f);
            clamp_linear_rgb_to_bt709(r, g, b, gamut);
            rgba[i * 4] = static_cast<uint16_t>(std::lround(srgb_oetf(r) * 65535.f));
            rgba[i * 4 + 1] = static_cast<uint16_t>(std::lround(srgb_oetf(g) * 65535.f));
            rgba[i * 4 + 2] = static_cast<uint16_t>(std::lround(srgb_oetf(b) * 65535.f));
        }
    });
}

/**
 * Encode LINEAR half-float RGB → Ultra HDR JPEG (HDR) or baseline JPEG (pure SDR).
 *
 * Capacity: uhdr_enc_set_target_display_peak_brightness sets displayRatioForFullHdr
 * (hdr_capacity_max) ≈ peak_nits/203. Prefer that field at display time — not ratioMax.
 *
 * Note (libultrahdr API-0, HDR raw only): set_min_max_content_boost may not fully
 * shrink gain-map ratioMax to content_peak; one-pass path can leave ratioMax near
 * 10000/203 ≈ 49. Keep target_display_peak_brightness for correct capacity.
 *
 * Pure SDR ([force_hdr] false and peak ≤ 1.0): baseline JPEG only — no gain map.
 *
 * HDR base defaults to that clamp-at-1.0 image, passed as [UHDR_SDR_IMG].
 * RAW can supply its separate camera-look SDR render in the same primaries.
 * API-0 would Reinhard-tone-map LINEAR input against a 10000-nit headroom and
 * darken the base (linear 1.0 lands near 0.5). The gain map then only restores
 * samples above 1. HDR mode stays the original linear picture.
 *
 * [fixed_peak_nits] > 0: skip full-frame peak scan (thumbs: 203 SDR / 1000 HDR).
 * [fixed_peak_nits] ≤ 0: p99.99 scan of max(R,G,B) (full pages).
 *
 * [cg] must match [rgba] primaries for Ultra HDR. Baseline SDR keeps those
 * primaries and embeds a matching sRGB-curve ICC (see encode_baseline_sdr_jpeg).
 */
int encode_linear_rgba_f16_to_uhdr(unsigned w, unsigned h, const uint16_t* rgba,
                                   const char* out_path, uhdr_color_gamut_t cg,
                                   float fixed_peak_nits, bool force_hdr, const uint8_t* sdr_base, StillEncodeQuality quality) {
    if (!rgba || !out_path || w == 0 || h == 0) return -1;

    // Only the three gamuts libultrahdr can tag/ICC-embed.
    if (cg != UHDR_CG_BT_709 && cg != UHDR_CG_DISPLAY_P3 && cg != UHDR_CG_BT_2100) {
        ALOGI("Unknown gamut %d → BT.709 tag (caller must have converted RGB if needed)", (int)cg);
        cg = UHDR_CG_BT_709;
    }

    float content_peak;
    float peak_nits;
    if (fixed_peak_nits > 0.f) {
        // Thumbs / known path: fixed MaxCLL, no pixel histogram.
        peak_nits = fixed_peak_nits;
        if (peak_nits < kSdrWhiteNits) peak_nits = kSdrWhiteNits;
        if (peak_nits > kMaxNits) peak_nits = kMaxNits;
        content_peak = peak_nits / kSdrWhiteNits;
        if (content_peak < 1.0f) content_peak = 1.0f;
    } else {
        const size_t pixels = static_cast<size_t>(w) * static_cast<size_t>(h);
        content_peak = scan_scrgb_peak(rgba, pixels);
        peak_nits = kSdrWhiteNits * content_peak;
        if (peak_nits < kSdrWhiteNits) peak_nits = kSdrWhiteNits;
        if (peak_nits > kMaxNits) peak_nits = kMaxNits;
    }

    // Pure SDR → baseline JPEG (no Ultra HDR gain map / no fake ratio > 1).
    if (!force_hdr && content_peak <= 1.0f) {
        return encode_baseline_sdr_jpeg(w, h, rgba, out_path, cg, quality);
    }

    uhdr_codec_private_t* enc = uhdr_create_encoder();
    if (!enc) {
        ALOGE("uhdr_create_encoder failed");
        return -1;
    }

    uhdr_raw_image_t img{};
    img.fmt = UHDR_IMG_FMT_64bppRGBAHalfFloat;
    img.cg = cg;
    img.ct = UHDR_CT_LINEAR;
    img.range = UHDR_CR_FULL_RANGE;
    img.w = w;
    img.h = h;
    img.planes[UHDR_PLANE_PACKED] = const_cast<uint16_t*>(rgba);
    img.stride[UHDR_PLANE_PACKED] = w;

    uhdr_error_info_t err = uhdr_enc_set_raw_image(enc, &img, UHDR_HDR_IMG);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_raw_image: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -2;
    }

    if (quality.exif_size) {
        std::vector<uint8_t> payload = {'E', 'x', 'i', 'f', 0, 0};
        payload.insert(payload.end(), quality.exif, quality.exif + quality.exif_size);
        uhdr_mem_block_t metadata{};
        metadata.data = payload.data();
        metadata.data_sz = metadata.capacity = payload.size();
        err = uhdr_enc_set_exif_data(enc, &metadata);
        if (err.error_code != UHDR_CODEC_OK) {
            uhdr_release_encoder(enc);
            return -6;
        }
    }

    // Quality: base + multi-channel gain map (libultrahdr default is 95/95).
    err = uhdr_enc_set_quality(enc, export_jpeg_quality(quality), UHDR_BASE_IMG);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_quality base: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }
    err = uhdr_enc_set_quality(enc, export_jpeg_quality(quality), UHDR_GAIN_MAP_IMG);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_quality gainmap: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }
    err = uhdr_enc_set_using_multi_channel_gainmap(enc, 1);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_using_multi_channel_gainmap: %s",
              err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }
    err = uhdr_enc_set_gainmap_gamma(enc, 1.0f);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_gainmap_gamma: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }
    // Keep the primary rendition at full size. Mid/Low and the custom downsize
    // toggle halve gain-map dimensions (one quarter of the pixels).
    err = uhdr_enc_set_gainmap_scale_factor(enc, quality.jpeg_gain_map_scale());
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_gainmap_scale_factor: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }
    err = uhdr_enc_set_preset(enc, UHDR_USAGE_BEST_QUALITY);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_preset: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }
    err = uhdr_enc_set_output_format(enc, UHDR_CODEC_JPG);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_output_format: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -6;
    }

    // Hint only — API-0 one-pass may still emit ratioMax ≈ 49; capacity is set below.
    err = uhdr_enc_set_min_max_content_boost(enc, 1.0f, content_peak);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_min_max_content_boost: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -7;
    }
    // Sets displayRatioForFullHdr / hdr_capacity_max ≈ peak_nits / 203.
    err = uhdr_enc_set_target_display_peak_brightness(enc, peak_nits);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_target_display_peak_brightness: %s",
              err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -7;
    }

    // RAW supplies its camera-look SDR plane before HDR expansion. Other codecs
    // keep the baseline-JPEG render, avoiding API-0's 10000-nit Reinhard map.
    const size_t sdr_pixels = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<uint8_t> sdr_rgba;
    if (!sdr_base) {
        sdr_rgba.resize(sdr_pixels * 4);
        const auto& srgb_codes = half_srgb_u8_table();
        hdr_parallel_pixels(sdr_pixels, hdr_pixel_jobs(sdr_pixels), [&](size_t begin, size_t end, unsigned) {
            for (size_t i = begin; i < end; ++i) {
                for (unsigned c = 0; c < 3; ++c) sdr_rgba[i * 4 + c] = srgb_codes[rgba[i * 4 + c]];
                sdr_rgba[i * 4 + 3] = 255;
            }
        });
        sdr_base = sdr_rgba.data();
    }
    uhdr_raw_image_t sdr_img{};
    sdr_img.fmt = UHDR_IMG_FMT_32bppRGBA8888;
    sdr_img.cg = cg;
    sdr_img.ct = UHDR_CT_SRGB;
    sdr_img.range = UHDR_CR_FULL_RANGE;
    sdr_img.w = w;
    sdr_img.h = h;
    sdr_img.planes[UHDR_PLANE_PACKED] = const_cast<uint8_t*>(sdr_base);
    sdr_img.stride[UHDR_PLANE_PACKED] = w;
    err = uhdr_enc_set_raw_image(enc, &sdr_img, UHDR_SDR_IMG);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_raw_image sdr: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -8;
    }

    // API-2: keep the raw SDR plane for gain-map computation and provide the
    // already encoded 4:4:4 rendition for assembly, avoiding internal 4:2:0 encode.
    JpegMemory base_jpeg;
    const int rc = encode_srgb_jpeg_u8(w, h, sdr_base, nullptr, cg, quality, &base_jpeg);
    if (rc != 0) {
        uhdr_release_encoder(enc);
        return rc;
    }
    uhdr_compressed_image_t base_img{};
    base_img.data = base_jpeg.data;
    base_img.data_sz = base_jpeg.size;
    base_img.capacity = base_jpeg.size;
    base_img.cg = cg;
    base_img.ct = UHDR_CT_SRGB;
    base_img.range = UHDR_CR_FULL_RANGE;
    err = uhdr_enc_set_compressed_image(enc, &base_img, UHDR_SDR_IMG);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_enc_set_compressed_image: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -9;
    }

    ALOGI("Ultra HDR encode content_peak=%.3f peak_nits=%.1f fixed=%d force_hdr=%d cg=%d %ux%u",
          content_peak, peak_nits, fixed_peak_nits > 0.f ? 1 : 0, force_hdr ? 1 : 0, (int)cg, w, h);

    err = uhdr_encode(enc);
    if (err.error_code != UHDR_CODEC_OK) {
        ALOGE("uhdr_encode: %s", err.has_detail ? err.detail : "error");
        uhdr_release_encoder(enc);
        return -3;
    }
    uhdr_compressed_image_t* stream = uhdr_get_encoded_stream(enc);
    if (!stream || !stream->data || stream->data_sz == 0) {
        ALOGE("uhdr_get_encoded_stream empty");
        uhdr_release_encoder(enc);
        return -4;
    }
    if (!write_file(out_path, stream->data, stream->data_sz)) {
        ALOGE("write Ultra HDR failed: %s", out_path);
        uhdr_release_encoder(enc);
        return -5;
    }
    ALOGI("Wrote Ultra HDR %ux%u peak=%.2f cg=%d → %s (%zu bytes)", w, h, content_peak, (int)cg,
          out_path, stream->data_sz);
    uhdr_release_encoder(enc);
    return 0;
}

namespace {

inline float clamp_nonneg(float v) {
    if (!std::isfinite(v) || v < 0.f) return 0.f;
    if (v > kMaxLinear) return kMaxLinear;
    return v;
}

}  // namespace

// Platform decoders produce extended-linear sRGB F16. Convert the captured
// buffer directly instead of allocating a second Bitmap and drawing with Canvas.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertExportGamut(
        JNIEnv* env, jclass, jobject jPixels, jint gamut) try {
    if (!jPixels || (gamut != 1 && gamut != 2)) return JNI_FALSE;
    const jlong bytes = env->GetDirectBufferCapacity(jPixels);
    auto* pixels = static_cast<uint8_t*>(env->GetDirectBufferAddress(jPixels));
    if (!pixels || bytes <= 0 || bytes % 8) return JNI_FALSE;
    skcms_ICCProfile source = *skcms_sRGB_profile(), destination{};
    skcms_SetTransferFunction(&source, skcms_Identity_TransferFunction());
    if (gamut == 2) {
        if (!make_linear_bt2020_profile(&destination)) return JNI_FALSE;
    } else {
        skcms_Init(&destination);
        skcms_SetTransferFunction(&destination, skcms_Identity_TransferFunction());
        skcms_Matrix3x3 matrix{};
        if (!skcms_PrimariesToXYZD50(0.680f, 0.320f, 0.265f, 0.690f, 0.150f,
                                    0.060f, 0.3127f, 0.3290f, &matrix)) return JNI_FALSE;
        skcms_SetXYZD50(&destination, &matrix);
        if (!skcms_MakeUsableAsDestination(&destination)) return JNI_FALSE;
    }
    const size_t count = static_cast<size_t>(bytes / 8);
    std::array<bool, 8> success{};
    const unsigned jobs = hdr_pixel_jobs(count);
    hdr_parallel_pixels(count, jobs, [&](size_t begin, size_t end, unsigned job) {
        // Both profiles are linear: the matrix commutes with premultiplication.
        // Transform associated RGB directly, preserving alpha without a divide.
        success[job] = skcms_Transform(pixels + begin * 8, skcms_PixelFormat_RGBA_hhhh,
            skcms_AlphaFormat_Unpremul, &source, pixels + begin * 8,
            skcms_PixelFormat_RGBA_hhhh, skcms_AlphaFormat_Unpremul, &destination, end - begin);
    });
    return std::all_of(success.begin(), success.begin() + jobs, [](bool ok) { return ok; }) ? JNI_TRUE : JNI_FALSE;
} catch (...) {
    return JNI_FALSE;
}

// Expose premultiplied F16 as straight float samples without a full-frame F32
// allocation. The mapper scans first, then modifies each independent pixel once.
struct ReaderTonePixels {
    uint16_t* data;
    size_t length;
    size_t size() const { return length; }
    float operator[](size_t i) const {
        const float a=half_to_float(data[(i/4)*4+3]);
        return i%4==3?a:(a>0.f?half_to_float(data[i])/a:0.f);
    }
    struct Sample {
        ReaderTonePixels& pixels; size_t i;
        operator float() const { return static_cast<const ReaderTonePixels&>(pixels)[i]; }
        Sample& operator=(float value) {
            const float a=half_to_float(pixels.data[(i/4)*4+3]);
            pixels.data[i]=float_to_half(i%4==3?value:value*a);return *this;
        }
        Sample& operator=(const Sample& value) { return *this=float(value); }
    };
    Sample operator[](size_t i) { return {*this,i}; }
};

// Reader-only presentation: source metadata and export pixels remain untouched.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_toneMapReaderPixels(
        JNIEnv* env, jclass, jbyteArray array, jobject direct, jint width, jint height,
        jint gamut, jint mapper, jfloat shoulder, jfloat cap, jboolean auto_curve, jfloatArray out_curve) try {
    if(width<=0||height<=0||mapper<1||mapper>6||gamut<0||gamut>2)return JNI_FALSE;
    const uint64_t count=uint64_t(width)*uint64_t(height);
    if(count>SIZE_MAX/8)return JNI_FALSE;
    const size_t bytes=size_t(count)*8;
    auto* data=direct?static_cast<uint16_t*>(env->GetDirectBufferAddress(direct)):nullptr;
    if(direct&&(!data||env->GetDirectBufferCapacity(direct)<jlong(bytes)))return JNI_FALSE;
    if(!direct&&(!array||size_t(env->GetArrayLength(array))<bytes))return JNI_FALSE;
    // Rare Java-backed fallback: copy once, avoiding a pinned Java heap while
    // the percentile scan and parallel mapper run. Captured native frames need
    // only the 512 KiB histogram, with no additional full-frame allocation.
    std::vector<uint16_t> storage;
    if(!data) {
        storage.resize(size_t(count)*4);data=storage.data();
        env->GetByteArrayRegion(array,0,jsize(bytes),reinterpret_cast<jbyte*>(data));
        if(env->ExceptionCheck())return JNI_FALSE;
    }
    ReaderTonePixels pixels{data,size_t(count)*4};
    // IDs follow the reader spinner: CPU and GPU are adjacent for each mapper.
    if(mapper==2||mapper==4||mapper==6) {
        if(!out_curve||env->GetArrayLength(out_curve)<3)return JNI_FALSE;
        const auto& space=gamut==2?skiv::rgb2020_xyz:gamut==1?skiv::rgbp3_xyz:skiv::rgb709_xyz;
        jfloat curve[3]{};
        if(mapper==6) {
            curve[0]=mpcvr_content_peak(pixels)*203.f;
        } else {
            const auto analysis=skiv::analyze_tone(pixels,space,mapper==4&&auto_curve);
            curve[0]=float(analysis.peak*80.);
            curve[1]=analysis.auto_tone.strength_ev;
            curve[2]=analysis.auto_tone.center_pq;
        }
        env->SetFloatArrayRegion(out_curve,0,3,curve);
        return env->ExceptionCheck()?JNI_FALSE:JNI_TRUE;
    }
    if(mapper==5) tone_map_mpcvr_in_place(pixels,gamut,mpcvr_content_peak(pixels));
    else tone_map_skiv_in_place(pixels,gamut,mapper==3,shoulder,cap,auto_curve);
    if(!direct)env->SetByteArrayRegion(array,0,jsize(bytes),reinterpret_cast<const jbyte*>(data));
    return env->ExceptionCheck()?JNI_FALSE:JNI_TRUE;
} catch (...) { return JNI_FALSE; }

// Tone mapping (when selected) has already run in the linear source gamut.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_packReaderSdrAnimation(
        JNIEnv* env, jclass, jobject source, jobject output, jint gamut, jboolean display_p3) try {
    const auto* rgba = static_cast<const uint16_t*>(env->GetDirectBufferAddress(source));
    const jlong bytes = env->GetDirectBufferCapacity(source);
    AndroidBitmapInfo bitmap{};
    if (!rgba || bytes <= 0 || AndroidBitmap_getInfo(env, output, &bitmap) != ANDROID_BITMAP_RESULT_SUCCESS ||
        bitmap.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || bitmap.stride < uint64_t(bitmap.width) * 4 ||
        uint64_t(bitmap.width) * bitmap.height > uint64_t(bytes) / 8 ||
        gamut < 0 || gamut > 2) return JNI_FALSE;

    const int output_gamut = display_p3 ? 1 : 0;
    const auto& srgb = half_srgb_table();
    void* destination = nullptr;
    if (AndroidBitmap_lockPixels(env, output, &destination) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    try {
        hdr_parallel_pixels(bitmap.height, hdr_pixel_jobs(size_t(bitmap.width) * bitmap.height),
            [&](size_t begin, size_t end, unsigned) {
                for (size_t y = begin; y < end; ++y) {
                    const uint16_t* pixel = rgba + y * bitmap.width * 4;
                    auto* out = static_cast<uint8_t*>(destination) + y * bitmap.stride;
                    for (unsigned x = 0; x < bitmap.width; ++x, pixel += 4, out += 4) {
                        const float alpha = half_to_float(pixel[3]);
                        if (alpha == 1.f && gamut == output_gamut) {
                            for (unsigned c = 0; c < 3; ++c) out[c] = uint8_t(srgb[pixel[c]] * 255.f + 0.5f);
                            out[3] = 255;
                            continue;
                        }
                        if (!(alpha > 0.f)) {
                            std::fill_n(out, 4, 0);
                            continue;
                        }
                        const float inv_alpha = 1.f / alpha;
                        float r = half_to_float(pixel[0]) * inv_alpha;
                        float g = half_to_float(pixel[1]) * inv_alpha;
                        float b = half_to_float(pixel[2]) * inv_alpha;
                        if (gamut == 2 && display_p3) {
                            // Linear BT.2020 to linear Display P3, both with D65 white.
                            const float nr = 1.34357830f * r - 0.28217967f * g - 0.06139861f * b;
                            const float ng = -0.06529749f * r + 1.07578791f * g - 0.01049046f * b;
                            b = 0.00282179f * r - 0.01959849f * g + 1.01677674f * b;
                            r = nr;
                            g = ng;
                        } else if (!display_p3) {
                            clamp_linear_rgb_to_bt709(r, g, b, gamut);
                        }
                        const float scale = alpha * 255.f;
                        // Associate alpha again after the nonlinear sRGB/P3 transfer.
                        out[0] = uint8_t(srgb_oetf(r) * scale + 0.5f);
                        out[1] = uint8_t(srgb_oetf(g) * scale + 0.5f);
                        out[2] = uint8_t(srgb_oetf(b) * scale + 0.5f);
                        out[3] = uint8_t(scale + 0.5f);
                    }
                }
            });
    } catch (...) {
        AndroidBitmap_unlockPixels(env, output);
        return JNI_FALSE;
    }
    return AndroidBitmap_unlockPixels(env, output) == ANDROID_BITMAP_RESULT_SUCCESS;
} catch (...) { return JNI_FALSE; }

int pack_linear_f16_for_direct(std::vector<uint16_t>& rgba, unsigned w, unsigned h, bool force_hdr,
                               uhdr_color_gamut_t cg, bool advanced_color, int transfer_cicp,
                               std::vector<uint8_t>& out_pixels, int* out_format, int* out_is_hdr,
                               float* out_boost, int* out_gamut, int* out_transfer,
                               unsigned max_threads) {
    if (w == 0 || h == 0) return -1;
    const size_t pixels = static_cast<size_t>(w) * static_cast<size_t>(h);
    if (rgba.size() < pixels * 4) return -1;

    const unsigned jobs = hdr_pixel_jobs(pixels, max_threads);
    std::array<float, 8> peaks{};
    hdr_parallel_pixels(pixels, jobs, [&](size_t begin, size_t end, unsigned job) {
        float peak = 0.f;
        for (size_t i = begin; i < end; i++) {
            const float r = half_to_float(rgba[i * 4 + 0]);
            const float g = half_to_float(rgba[i * 4 + 1]);
            const float b = half_to_float(rgba[i * 4 + 2]);
            float a = half_to_float(rgba[i * 4 + 3]);
            if (!std::isfinite(a) || a <= 0.f) continue;
            if (a > 1.f) a = 1.f;
            // Buffers are straight-alpha. Invisible RGB must not force HDR mode;
            // evaluate the linear contribution that Android actually composites.
            float m = fmax3(r, g, b) * a;
            if (std::isfinite(m) && m > peak) peak = m;
        }
        peaks[job] = peak;
    });
    float peak = *std::max_element(peaks.begin(), peaks.end());
    if (peak < 1.f) peak = 1.f;
    if (peak > kMaxLinear) peak = kMaxLinear;

    const bool is_hdr = force_hdr || peak > 1.25f;
    // HDR always preserves its working gamut and F16 precision. The optional
    // advanced-color setting only controls SDR. Kotlin tags the matching space.
    const bool preserve_color = advanced_color || is_hdr;
    const bool preserve_p3 = preserve_color && cg == UHDR_CG_DISPLAY_P3;
    const bool preserve_bt2100 = preserve_color && cg == UHDR_CG_BT_2100;
    const bool need_rematrix = (cg == UHDR_CG_DISPLAY_P3 || cg == UHDR_CG_BT_2100) &&
        !preserve_p3 && !preserve_bt2100;

    // Rematrix in-place — never hold a second full-frame F16 buffer.
    if (need_rematrix) {
        hdr_parallel_pixels(pixels, jobs, [&](size_t begin, size_t end, unsigned) {
            for (size_t i = begin; i < end; i++) {
                float r = half_to_float(rgba[i * 4 + 0]);
                float g = half_to_float(rgba[i * 4 + 1]);
                float b = half_to_float(rgba[i * 4 + 2]);
                float a = half_to_float(rgba[i * 4 + 3]);
                if (cg == UHDR_CG_DISPLAY_P3) {
                    linear_p3_to_bt709(r, g, b);
                } else {
                    linear_bt2020_to_bt709(r, g, b);
                }
                r = clamp_nonneg(r);
                g = clamp_nonneg(g);
                b = clamp_nonneg(b);
                if (!std::isfinite(a) || a < 0.f) a = 0.f;
                if (a > 1.f) a = 1.f;
                rgba[i * 4 + 0] = float_to_half(r);
                rgba[i * 4 + 1] = float_to_half(g);
                rgba[i * 4 + 2] = float_to_half(b);
                rgba[i * 4 + 3] = float_to_half(a);
            }
        });
        ALOGI("direct pack rematrix cg=%d → BT.709 %ux%u (in-place)", (int)cg, w, h);
    }

    // Pixel gamut after pack (for Bitmap ColorSpace).
    int pixel_gamut = 0;
    if (preserve_p3) {
        pixel_gamut = 1;
    } else if (preserve_bt2100) {
        pixel_gamut = 2;
    }
    if (out_gamut) *out_gamut = pixel_gamut;
    if (out_transfer) {
        *out_transfer = preserve_bt2100 ? transfer_cicp : 0;
    }

    // HDR always needs extended F16. Advanced color keeps deep precision for all
    // gamuts, including SDR P3/BT.2020 (never silently quantize those paths to 8-bit).
    const bool use_f16 = is_hdr || advanced_color;
    if (out_is_hdr) *out_is_hdr = is_hdr ? 1 : 0;
    if (out_boost) *out_boost = is_hdr ? peak : 1.f;
    if (out_format) *out_format = use_f16 ? 1 : 0;

    if (use_f16) {
        // Android Canvas/View rendering requires premultiplied bitmap storage.
        // Decoder handoff is straight alpha, so associate it once at this final
        // presentation boundary, after gamut conversion and peak measurement.
        uint16_t max_half = float_to_half(kMaxLinear);
        if (half_to_float(max_half) > kMaxLinear) --max_half;
        const bool associate_alpha = !export_pixels_capture();
        const bool preserve_extended = export_pixels_preserve_scrgb();
        hdr_parallel_pixels(pixels, jobs, [&](size_t begin, size_t end, unsigned) {
            for (size_t i = begin; i < end; i++) {
                // Most stills are opaque and already valid linear half samples.
                // Their positive finite half codes are ordered: leave them in place.
                if (rgba[i * 4 + 3] == 0x3c00 && rgba[i * 4] <= max_half &&
                    rgba[i * 4 + 1] <= max_half && rgba[i * 4 + 2] <= max_half) continue;
                float r = half_to_float(rgba[i * 4 + 0]);
                float g = half_to_float(rgba[i * 4 + 1]);
                float b = half_to_float(rgba[i * 4 + 2]);
                float a = half_to_float(rgba[i * 4 + 3]);
                if (!std::isfinite(a) || a < 0.f) a = 0.f;
                if (a > 1.f) a = 1.f;
                // Keep the existing black RGB for invisible pixels, including
                // when an output format drops alpha entirely.
                const float association = associate_alpha || (!preserve_extended && a <= 0.f) ? a : 1.f;
                auto bound = [&](float v) {
                    return preserve_extended ? sanitize_working<uint16_t>(v, true) : clamp_nonneg(v);
                };
                rgba[i * 4 + 0] = float_to_half(bound(r) * association);
                rgba[i * 4 + 1] = float_to_half(bound(g) * association);
                rgba[i * 4 + 2] = float_to_half(bound(b) * association);
                rgba[i * 4 + 3] = float_to_half(a);
            }
        });
        // Leave packed F16 in [rgba] — no second 66 MiB memcpy buffer.
        out_pixels.clear();
        ALOGI("direct pack F16 %ux%u peak=%.3f hdr=%d advanced=%d gamut=%d tf=%d", w, h, peak,
              is_hdr ? 1 : 0, advanced_color ? 1 : 0, pixel_gamut, transfer_cicp);
        return 0;
    }

    // SDR 8888: IEC 61966-2-1 sRGB OETF (also used for Display P3 tagging — same curve).
    // Every input is an integer half code, so this table is exact rather than an
    // approximation. Keep float results until after encoded-alpha multiplication.
    const auto& srgb_half = half_srgb_table();
    out_pixels.resize(pixels * 4);
    hdr_parallel_pixels(pixels, jobs, [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; i++) {
            float a = half_to_float(rgba[i * 4 + 3]);
            if (!std::isfinite(a) || a < 0.f) a = 0.f;
            if (a > 1.f) a = 1.f;
            // RGBA_8888 is premultiplied in its encoded color space.
            out_pixels[i * 4 + 0] = static_cast<uint8_t>(srgb_half[rgba[i * 4 + 0]] * a * 255.f + 0.5f);
            out_pixels[i * 4 + 1] = static_cast<uint8_t>(srgb_half[rgba[i * 4 + 1]] * a * 255.f + 0.5f);
            out_pixels[i * 4 + 2] = static_cast<uint8_t>(srgb_half[rgba[i * 4 + 2]] * a * 255.f + 0.5f);
            out_pixels[i * 4 + 3] = static_cast<uint8_t>(a * 255.f + 0.5f);
        }
    });
    // Drop F16 staging before caller allocates the Java byte[] / Bitmap.
    rgba.clear();
    rgba.shrink_to_fit();
    ALOGI("direct pack SDR 8888 %ux%u peak=%.3f advanced=%d pixel_gamut=%d preserve_p3=%d", w, h,
          peak, advanced_color ? 1 : 0, pixel_gamut, preserve_p3 ? 1 : 0);
    return 0;
}

jbyteArray pack_direct_to_jbyte_array(JNIEnv* env, std::vector<uint16_t>& rgba, unsigned w,
                                      unsigned h, bool force_hdr, uhdr_color_gamut_t cg,
                                      bool advanced_color, int transfer_cicp, jintArray jOutInfo,
                                      jfloatArray jOutBoost) {
    if (!env || !jOutInfo || !jOutBoost) return nullptr;
    std::vector<uint8_t> sdr;
    int format = 0, is_hdr = 0, gamut = 0, tf = 0;
    float boost = 1.f;
    if (pack_linear_f16_for_direct(rgba, w, h, force_hdr, cg, advanced_color, transfer_cicp, sdr,
                                   &format, &is_hdr, &boost, &gamut, &tf) != 0) {
        return nullptr;
    }
    jint info[6] = {static_cast<jint>(w), static_cast<jint>(h), format, is_hdr, gamut, tf};
    env->SetIntArrayRegion(jOutInfo, 0, 6, info);
    env->SetFloatArrayRegion(jOutBoost, 0, 1, &boost);

    // Preserve the exact packed samples and metadata. Reader capture moves the
    // vector; the empty array is only the legacy JNI success token.
    if (format == 1 ? retain_reader_pixels(rgba) : retain_reader_pixels(sdr)) {
        return env->NewByteArray(0);
    }
    jbyteArray result = nullptr;
    if (format == 1) {
        // F16 still lives in rgba — copy once to Java, then free native immediately.
        const size_t nbytes = rgba.size() * sizeof(uint16_t);
        if (nbytes == 0 || nbytes > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
            return nullptr;
        }
        result = env->NewByteArray(static_cast<jsize>(nbytes));
        if (result) {
            env->SetByteArrayRegion(result, 0, static_cast<jsize>(nbytes),
                                    reinterpret_cast<const jbyte*>(rgba.data()));
        }
        rgba.clear();
        rgba.shrink_to_fit();
    } else {
        // pack already freed rgba; only sdr remains.
        if (sdr.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
            return nullptr;
        }
        result = env->NewByteArray(static_cast<jsize>(sdr.size()));
        if (result) {
            env->SetByteArrayRegion(result, 0, static_cast<jsize>(sdr.size()),
                                    reinterpret_cast<const jbyte*>(sdr.data()));
        }
    }
    return result;
}

template<class Sample>
void scale_rgba_working(std::vector<Sample>& rgba,unsigned& w,unsigned& h,unsigned max_edge) {
    const unsigned edge=std::max(w,h);
    if(!max_edge||!w||!h||edge<=max_edge)return;
    const unsigned nw=std::max(1u,static_cast<unsigned>(uint64_t(w)*max_edge/edge));
    const unsigned nh=std::max(1u,static_cast<unsigned>(uint64_t(h)*max_edge/edge));
    std::vector<Sample> out(size_t(nw)*nh*4);
    for(unsigned y=0;y<nh;++y) {
        const double top=double(y)*h/nh,bottom=double(y+1)*h/nh;
        const unsigned y0=static_cast<unsigned>(top),y1=std::min(h,static_cast<unsigned>(std::ceil(bottom)));
        for(unsigned x=0;x<nw;++x) {
            const double left=double(x)*w/nw,right=double(x+1)*w/nw;
            const unsigned x0=static_cast<unsigned>(left),x1=std::min(w,static_cast<unsigned>(std::ceil(right)));
            double sum[4]={0,0,0,0},area=0;
            for(unsigned sy=y0;sy<y1;++sy) {
                const double wy=std::min(bottom,double(sy+1))-std::max(top,double(sy));
                for(unsigned sx=x0;sx<x1;++sx) {
                    const double weight=wy*(std::min(right,double(sx+1))-std::max(left,double(sx)));
                    const size_t i=(size_t(sy)*w+sx)*4;
                    const float a=read_working(rgba[i+3]);
                    const double alpha=std::isfinite(a)?std::clamp(a,0.f,1.f):0.f;
                    if(alpha>0)for(unsigned c=0;c<3;++c) {
                        const float v=read_working(rgba[i+c]);
                        if(std::isfinite(v))sum[c]+=double(v)*alpha*weight;
                    }
                    sum[3]+=alpha*weight;area+=weight;
                }
            }
            const size_t o=(size_t(y)*nw+x)*4;
            for(unsigned c=0;c<3;++c)out[o+c]=store_working<Sample>(sum[3]>0?static_cast<float>(sum[c]/sum[3]):0.f);
            out[o+3]=store_working<Sample>(area>0?static_cast<float>(sum[3]/area):0.f);
        }
    }
    rgba.swap(out);w=nw;h=nh;
}
void scale_rgba_f32_max_edge(std::vector<float>& rgba,unsigned& w,unsigned& h,unsigned max_edge) {
    scale_rgba_working(rgba,w,h,max_edge);
}
void scale_rgba_f16_max_edge(std::vector<uint16_t>& rgba,unsigned& w,unsigned& h,unsigned max_edge) {
    scale_rgba_working(rgba,w,h,max_edge);
}

jbyteArray retain_export_f32(JNIEnv* env, std::vector<float>& rgba, unsigned w, unsigned h,
    uhdr_color_gamut_t cg, bool hdr, int transfer, jintArray info, jfloatArray boost) {
    if (!export_pixels_capture() || !w || !h || rgba.size() < size_t(w)*h*4 ||
        env->GetArrayLength(info) < 6 || env->GetArrayLength(boost) < 1) return nullptr;
    float peak = 1.f;
    for (size_t i = 0; i < size_t(w)*h; ++i) {
        if (!(rgba[4*i+3] > 0.f)) continue;
        for (unsigned c = 0; c < 3; ++c) if (std::isfinite(rgba[4*i+c])) peak = std::max(peak, rgba[4*i+c]);
    }
    const jint meta[] = {jint(w), jint(h), 2, hdr || peak > 1.25f, cg == UHDR_CG_BT_2100 ? 2 : cg == UHDR_CG_DISPLAY_P3 ? 1 : 0, transfer};
    env->SetIntArrayRegion(info, 0, 6, meta);
    env->SetFloatArrayRegion(boost, 0, 1, &peak);
    jbyteArray token = env->NewByteArray(0);
    if (!token || env->ExceptionCheck() || !retain_reader_pixels(rgba)) return nullptr;
    return token;
}

namespace {

constexpr int kExportJpeg = 0;
constexpr int kExportJpegHdr = 1;
constexpr int kExportJxl = 2;
constexpr int kExportJxlHdr = 3;
constexpr int kExportAvif = 4;
constexpr int kExportAvifPq = 5;
constexpr int kExportAvifGainMap = 6;
constexpr int kExportJxlPq = 7;
constexpr int kExportJxlHlg = 8;
constexpr int kExportAvifHlg = 9;
constexpr int kExportJxlGainMap = 10;

uhdr_color_gamut_t export_gamut(int gamut) {
    if (gamut == 1) return UHDR_CG_DISPLAY_P3;
    if (gamut == 2) return UHDR_CG_BT_2100;
    return UHDR_CG_BT_709;
}

void unpremultiply_f16(uint16_t* rgba, size_t pixels) {
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; i++) {
            if (rgba[i * 4 + 3] == 0x3c00 && rgba[i * 4] < 0x7c00 &&
                rgba[i * 4 + 1] < 0x7c00 && rgba[i * 4 + 2] < 0x7c00) continue;
            float a = half_to_float(rgba[i * 4 + 3]);
            if (!std::isfinite(a) || a <= 0.f) {
                rgba[i * 4 + 0] = float_to_half(0.f);
                rgba[i * 4 + 1] = float_to_half(0.f);
                rgba[i * 4 + 2] = float_to_half(0.f);
                rgba[i * 4 + 3] = float_to_half(0.f);
                continue;
            }
            if (a > 1.f) a = 1.f;
            float r = half_to_float(rgba[i * 4 + 0]) / a;
            float g = half_to_float(rgba[i * 4 + 1]) / a;
            float b = half_to_float(rgba[i * 4 + 2]) / a;
            rgba[i * 4 + 0] = float_to_half(std::isfinite(r) && r > 0.f ? r : 0.f);
            rgba[i * 4 + 1] = float_to_half(std::isfinite(g) && g > 0.f ? g : 0.f);
            rgba[i * 4 + 2] = float_to_half(std::isfinite(b) && b > 0.f ? b : 0.f);
            rgba[i * 4 + 3] = float_to_half(a);
        }
    });
}

void unpremultiply_u8(uint8_t* rgba, size_t pixels) {
    hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
        for (size_t i = begin; i < end; i++) {
            const unsigned a = rgba[i * 4 + 3];
            if (a == 0) {
                rgba[i * 4 + 0] = 0;
                rgba[i * 4 + 1] = 0;
                rgba[i * 4 + 2] = 0;
                continue;
            }
            if (a == 255) continue;
            for (int c = 0; c < 3; c++) {
                const unsigned v = (static_cast<unsigned>(rgba[i * 4 + c]) * 255u + a / 2u) / a;
                rgba[i * 4 + c] = static_cast<uint8_t>(v > 255u ? 255u : v);
            }
        }
    });
}

int encode_srgb_jpeg_u8(unsigned w, unsigned h, const uint8_t* rgba, const char* out_path,
                        uhdr_color_gamut_t cg, StillEncodeQuality quality, JpegMemory* memory) {
    if (!rgba || (!out_path && !memory) || w == 0 || h == 0) return -40;
    std::vector<uint8_t> composited;
    const size_t count = size_t(w)*h;
    const bool transparent = [&] {
        for (size_t i = 0; i < count; ++i) if (rgba[4*i+3] != 255) return true;
        return false;
    }();
    if (transparent) {
        composited.resize(count*4);
        std::array<float, 256> linear{};
        for (unsigned i = 0; i < 256; ++i) linear[i] = srgb_eotf(i/255.f);
        hdr_parallel_pixels(count, hdr_pixel_jobs(count), [&](size_t begin, size_t end, unsigned) {
            for (size_t i = begin; i < end; ++i) {
                const float alpha = rgba[4*i+3]/255.f;
                for (unsigned c = 0; c < 3; ++c) composited[4*i+c] = linear_to_srgb_u8(linear[rgba[4*i+c]]*alpha);
                composited[4*i+3] = 255;
            }
        });
        rgba = composited.data();
    }
    FILE* fp = memory ? nullptr : fopen(out_path, "wb");
    if (!memory && !fp) return -41;
    jpeg_compress_struct cinfo{};
    JpegErr jerr{};
    cinfo.err = jpeg_std_error(&jerr.pub);
    jerr.pub.error_exit = jpeg_err_exit;
    if (setjmp(jerr.jump)) {
        jpeg_destroy_compress(&cinfo);
        if (fp) fclose(fp);
        return -42;
    }
    jpeg_create_compress(&cinfo);
    if (memory) jpeg_mem_dest(&cinfo, &memory->data, &memory->size);
    else jpeg_stdio_dest(&cinfo, fp);
    cinfo.image_width = w;
    cinfo.image_height = h;
    cinfo.input_components = 4;
    cinfo.in_color_space = JCS_EXT_RGBA;
    jpeg_set_defaults(&cinfo);
    jpeg_set_quality(&cinfo, export_jpeg_quality(quality), TRUE);
    cinfo.optimize_coding = TRUE;
    cinfo.comp_info[0].h_samp_factor = 1;
    cinfo.comp_info[0].v_samp_factor = 1;
    cinfo.comp_info[1].h_samp_factor = 1;
    cinfo.comp_info[1].v_samp_factor = 1;
    cinfo.comp_info[2].h_samp_factor = 1;
    cinfo.comp_info[2].v_samp_factor = 1;
    jpeg_start_compress(&cinfo, TRUE);
    write_export_exif(&cinfo, quality);
    auto icc = ultrahdr::IccHelper::writeIccProfile(UHDR_CT_SRGB, cg);
    if (!icc || !icc->getData() || icc->getLength() == 0) {
        jpeg_destroy_compress(&cinfo);
        if (fp) fclose(fp);
        return -43;
    }
    const auto len = static_cast<unsigned int>(icc->getLength());
    if (len > 65533u) {
        jpeg_destroy_compress(&cinfo);
        if (fp) fclose(fp);
        return -44;
    }
    jpeg_write_marker(&cinfo, JPEG_APP0 + 2, static_cast<const JOCTET*>(icc->getData()), len);
    while (cinfo.next_scanline < cinfo.image_height) {
        JSAMPROW row = const_cast<uint8_t*>(rgba) + static_cast<size_t>(cinfo.next_scanline) * w * 4;
        jpeg_write_scanlines(&cinfo, &row, 1);
    }
    jpeg_finish_compress(&cinfo);
    jpeg_destroy_compress(&cinfo);
    if (fp) fclose(fp);
    return 0;
}

}  // namespace

/**
 * Encode a reader bitmap or a full-res direct pack.
 * mode: 0 JPEG, 1 Ultra HDR JPEG, 2 SDR JXL, 3 HDR JXL, 4 SDR AVIF, 5 PQ AVIF, 6 ISO AVIF, 7 PQ JXL, 8 HLG JXL, 9 HLG AVIF, 10 gain-map JXL.
 * 8-bit samples are already encoded. F16 samples are linear. SDR JPEG
 * apply the sRGB curve and embed an ICC profile for the pixel primaries
 * (BT.709, Display P3, or BT.2020). JXL keeps linear half precision and those primaries.
 * 8-bit JPEG (HDR) stays a baseline JPEG. There is no headroom to put in a gain map.
 */
int encode_still_export_f32(float*,unsigned,unsigned,int,int,const char*,StillEncodeQuality,const float*);

static bool gain_map_export_mode(int mode) {
    return mode == kExportJpegHdr || mode == kExportAvifGainMap || mode == kExportJxlGainMap;
}

static bool tone_map_export_mode(int mode) {
    return mode == kExportJpeg || mode == kExportJxl || mode == kExportAvif || gain_map_export_mode(mode);
}

// JNI settings are immutable per queued export, never reader/display controls.
static bool read_tone_controls(JNIEnv* env,jfloatArray controls,StillEncodeQuality& quality) {
    if(!controls)return true;
    if(env->GetArrayLength(controls)!=4)return false;
    float v[4];env->GetFloatArrayRegion(controls,0,4,v);
    if(env->ExceptionCheck())return false;
    for(float value:v)if(!std::isfinite(value))return false;
    if(v[0]<0.f||v[0]>3.f||v[0]!=std::floor(v[0])||v[1]<0.f||v[1]>.95f||v[2]<204.f||v[2]>10000.f)return false;
    if(v[3]!=0.f&&v[3]!=1.f)return false;
    quality.sdr_mapper=int(v[0]);quality.sdr_shoulder=v[1];quality.sdr_range_nits=v[2];quality.sdr_auto_curve=v[3]==1.f;
    return true;
}

int encode_still_export(const uint8_t* src, size_t src_len, unsigned w, unsigned h, bool f16,
                        int gamut, int mode, bool premultiplied, const char* out_path, size_t sdr_offset = 0,
                        StillEncodeQuality quality = 1, bool mutable_input = false) {
    if (!src || !out_path || w == 0 || h == 0 || mode < 0 || mode > kExportJxlGainMap) return -50;
    const size_t pixels = static_cast<size_t>(w) * static_cast<size_t>(h);
    const size_t bpp = f16 ? 8u : 4u;
    if (pixels == 0 || pixels > 80000000u || src_len < pixels * bpp) return -51;
    if (sdr_offset && (!f16 || sdr_offset != pixels * 8u || sdr_offset > src_len || pixels * 8u > src_len - sdr_offset)) return -51;
    // The JXL gain map and SDR mapper consume linear float pixels.
    if (f16 && (mode == kExportJxlGainMap ||
                (quality.sdr_mapper != 0 && !quality.jxl_scrgb && tone_map_export_mode(mode)))) {
        std::vector<float> linear(pixels*4),base(sdr_offset?pixels*4:0);
        const auto* half=reinterpret_cast<const uint16_t*>(src);
        for(size_t i=0;i<pixels*4;++i)linear[i]=half_to_float(half[i]);
        if(premultiplied)for(size_t i=0;i<pixels;++i) {
            const float alpha=linear[i*4+3];
            for(unsigned c=0;c<3;++c)linear[i*4+c]=alpha>0.f?linear[i*4+c]/alpha:0.f;
        }
        if(sdr_offset) {
            const auto* encoded=reinterpret_cast<const uint16_t*>(src+sdr_offset);
            for(size_t i=0;i<pixels*4;++i)base[i]=i%4==3?encoded[i]/65535.f:srgb_eotf(encoded[i]/65535.f);
        }
        return encode_still_export_f32(linear.data(),w,h,gamut,mode,out_path,quality,base.empty()?nullptr:base.data());
    }
    uhdr_color_gamut_t cg = export_gamut(gamut);
    const bool srgb_clamp = quality.srgb_clamp && !quality.jxl_scrgb;
    if (f16) {
        std::vector<uint16_t> rgba_storage;
        auto* rgba = reinterpret_cast<uint16_t*>(const_cast<uint8_t*>(src));
        if (!mutable_input) {
            rgba_storage.resize(pixels * 4);
            memcpy(rgba_storage.data(), src, pixels * 8);
            rgba = rgba_storage.data();
        }
        if (premultiplied) unpremultiply_f16(rgba, pixels);
        if (srgb_clamp) {
            clamp_export_f16(rgba, pixels, gamut);
            cg = UHDR_CG_BT_709;
        }
        std::vector<uint16_t> sdr_storage;
        const uint16_t* sdr_base = sdr_offset ? reinterpret_cast<const uint16_t*>(src + sdr_offset) : nullptr;
        if (srgb_clamp && sdr_base) {
            sdr_storage.assign(sdr_base, sdr_base + pixels * 4);
            clamp_export_srgb16(sdr_storage.data(), pixels, gamut);
            sdr_base = sdr_storage.data();
        }
        if (mode == kExportAvifHlg) return encode_avif_f16(w, h, rgba, cg, 3, out_path, quality);
        if (mode >= kExportAvif && mode <= kExportAvifGainMap) {
            return encode_avif_f16(w, h, rgba, cg, mode - kExportAvif, out_path, quality,
                                   sdr_base);
        }
        if (mode == kExportJpegHdr) {
            bool transparent = false;
            for (size_t i = 0; i < pixels; ++i) if (rgba[4*i+3] != 0x3c00) { transparent = true; break; }
            if (transparent) {
                for (size_t i = 0; i < pixels; ++i) {
                    float alpha = half_to_float(rgba[4*i+3]);
                    alpha = std::isfinite(alpha) ? std::clamp(alpha, 0.f, 1.f) : 0.f;
                    for (unsigned c = 0; c < 3; ++c) rgba[4*i+c] = float_to_half(half_to_float(rgba[4*i+c])*alpha);
                    rgba[4*i+3] = 0x3c00;
                }
            }
            // JPEG's base is inherently 8-bit; retain the paired RAW render at
            // 16-bit until this codec boundary. AVIF consumes it directly above.
            std::vector<uint8_t> base(sdr_offset ? pixels*4 : 0);
            if (sdr_offset) {
                const auto* source_base = sdr_base;
                hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
                    for (size_t i = begin; i < end; ++i) {
                        for (unsigned c = 0; c < 3; ++c) base[i*4+c] = static_cast<uint8_t>((source_base[i*4+c]*255u+32767u)/65535u);
                        base[i*4+3] = 255;
                    }
                });
            }
            return encode_linear_rgba_f16_to_uhdr(w, h, rgba, out_path, cg, 0.f, true,
                                                  sdr_offset ? base.data() : nullptr, quality);
        }
        if (mode == kExportJxl || mode == kExportJxlHdr || mode == kExportJxlPq || mode == kExportJxlHlg) {
            return encode_jxl_f16(w, h, rgba, cg, mode != kExportJxl, out_path, quality, mode == kExportJxlPq, mode == kExportJxlHlg);
        }
        return encode_baseline_sdr_jpeg(w, h, rgba, out_path, cg, quality);
    }
    std::vector<uint8_t> rgba_storage;
    auto* rgba = const_cast<uint8_t*>(src);
    if (!mutable_input) {
        rgba_storage.assign(src, src + pixels * 4);
        rgba = rgba_storage.data();
    }
    if (premultiplied) unpremultiply_u8(rgba, pixels);
    if (srgb_clamp) {
        clamp_export_srgb8(rgba, pixels, gamut);
        cg = UHDR_CG_BT_709;
    }
    if (mode == kExportAvif) return encode_avif_u8(w, h, rgba, cg, out_path, quality);
    if (mode == kExportJxl) return encode_jxl_u8(w, h, rgba, cg, out_path, quality);
    if (mode == kExportJxlGainMap) {
        std::array<float, 256> linear_codes{};
        for (size_t c = 0; c < linear_codes.size(); ++c) linear_codes[c] = srgb_eotf(c / 255.f);
        std::vector<float> linear(pixels * 4);
        hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
            for (size_t i = begin; i < end; ++i) {
                for (unsigned c = 0; c < 3; ++c) linear[i*4+c] = linear_codes[rgba[i*4+c]];
                linear[i*4+3] = rgba[i*4+3] / 255.f;
            }
        });
        return encode_jxl_gain_map(w, h, linear.data(), cg, out_path, quality, nullptr);
    }
    if (mode == kExportJxlHdr || mode >= kExportAvifPq) {
        std::vector<uint16_t> linear(pixels * 4);
        std::array<uint16_t, 256> table{};
        for (size_t c = 0; c < table.size(); ++c) table[c] = float_to_half(srgb_eotf(c / 255.f));
        hdr_parallel_pixels(pixels, hdr_pixel_jobs(pixels), [&](size_t begin, size_t end, unsigned) {
            for (size_t i = begin; i < end; ++i) {
                for (unsigned c = 0; c < 3; ++c) linear[i * 4 + c] = table[rgba[i * 4 + c]];
                linear[i * 4 + 3] = float_to_half(rgba[i * 4 + 3] / 255.f);
            }
        });
        std::vector<uint8_t>().swap(rgba_storage);
        if (mode == kExportAvifHlg) return encode_avif_f16(w, h, linear.data(), cg, 3, out_path, quality);
        if (mode >= kExportAvifPq && mode <= kExportAvifGainMap) {
            return encode_avif_f16(w, h, linear.data(), cg, mode - kExportAvif, out_path, quality);
        }
        return encode_jxl_f16(w, h, linear.data(), cg, true, out_path, quality, mode == kExportJxlPq, mode == kExportJxlHlg);
    }
    return encode_srgb_jpeg_u8(w, h, rgba, out_path, cg, quality);
}

int encode_still_export_f32(float* src,unsigned w,unsigned h,int gamut,int mode,
                            const char* path,StillEncodeQuality quality,const float* sdr_base) {
    if(!src||!path||!w||!h||mode<0||mode>kExportJxlGainMap||uint64_t(w)*h>80000000)return -50;
    auto cg=export_gamut(gamut);const size_t pixels=size_t(w)*h;
    const bool srgb_clamp=quality.srgb_clamp&&!quality.jxl_scrgb;
    std::vector<float> sdr_storage;
    if(srgb_clamp) {
        clamp_export_f32(src,pixels,gamut);cg=UHDR_CG_BT_709;
        if(sdr_base) {sdr_storage.assign(sdr_base,sdr_base+pixels*4);clamp_export_f32(sdr_storage.data(),pixels,gamut);sdr_base=sdr_storage.data();}
    }
    std::vector<float> mapped;
    if(quality.sdr_mapper!=0&&!quality.jxl_scrgb&&tone_map_export_mode(mode)) {
        float peak=0.f;
        for(size_t i=0;i<pixels;++i)if(std::isfinite(src[i*4+3])&&src[i*4+3]>0.f)
            for(unsigned c=0;c<3;++c)if(std::isfinite(src[i*4+c]))peak=std::max(peak,src[i*4+c]);
        if(peak>1.f) {
            const int working_gamut=cg==UHDR_CG_BT_2100?2:cg==UHDR_CG_DISPLAY_P3?1:0;
            if (quality.sdr_mapper == 3) {
                mapped = tone_map_mpcvr_base(std::vector<float>(src, src + pixels * 4), working_gamut, peak);
            } else {
                mapped = tone_map_skiv_base(std::vector<float>(src, src + pixels * 4), working_gamut,
                    quality.sdr_mapper == 2, quality.sdr_shoulder, quality.sdr_range_nits, quality.sdr_auto_curve);
            }
            if (gain_map_export_mode(mode)) sdr_base = mapped.data();
            else src=mapped.data();
        }
    }
    if (mode == kExportJxlGainMap) return encode_jxl_gain_map(w, h, src, cg, path, quality, sdr_base);
    if(mode==kExportJxl||mode==kExportJxlHdr||mode==kExportJxlPq||mode==kExportJxlHlg)
        return encode_jxl_f32(w,h,src,cg,mode!=kExportJxl,path,quality,mode==kExportJxlPq,mode==kExportJxlHlg);
    if(mode==kExportAvifHlg) return encode_avif_f32(w,h,src,cg,3,path,quality);
    if(mode>=kExportAvif&&mode<=kExportAvifGainMap)
        return encode_avif_f32(w,h,src,cg,mode-kExportAvif,path,quality,sdr_base);
    if(mode==kExportJpeg) {
        std::vector<uint8_t> rgba(pixels*4);
        for(size_t i=0;i<pixels;++i) {
            const float alpha=std::isfinite(src[i*4+3])?std::clamp(src[i*4+3],0.f,1.f):0.f;
            for(unsigned c=0;c<3;++c)rgba[i*4+c]=linear_to_srgb_u8(src[i*4+c]*alpha);
            rgba[i*4+3]=255;
        }
        return encode_srgb_jpeg_u8(w,h,rgba.data(),path,cg,quality);
    }
    // Ultra HDR's public codec accepts linear half, not float32. Narrow only at
    // this external boundary; its JPEG base is necessarily 8-bit.
    std::vector<uint16_t> half(pixels*4);std::vector<uint8_t> base(sdr_base?pixels*4:0);
    for(size_t i=0;i<pixels;++i) {
        const float alpha=std::isfinite(src[i*4+3])?std::clamp(src[i*4+3],0.f,1.f):0.f;
        for(unsigned c=0;c<3;++c) {
            float v=src[i*4+c]*alpha;if(!std::isfinite(v))v=0.f;
            half[i*4+c]=float_to_half(std::clamp(v,0.f,kMaxLinear));
            if(sdr_base)base[i*4+c]=linear_to_srgb_u8(sdr_base[i*4+c]*alpha);
        }
        half[i*4+3]=float_to_half(1.f);if(sdr_base)base[i*4+3]=255;
    }
    return encode_linear_rgba_f16_to_uhdr(w,h,half.data(),path,cg,0.f,true,sdr_base?base.data():nullptr,quality);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeHlgFrameJxl(JNIEnv* env, jclass, jobject bitmap, jstring path) try {
    AndroidBitmapInfo info{};
    if (!bitmap || !path || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return -51;
    const bool f16 = info.format == ANDROID_BITMAP_FORMAT_RGBA_F16;
    const size_t count = size_t(info.width) * info.height;
    if ((!f16 && info.format != ANDROID_BITMAP_FORMAT_RGBA_1010102) ||
        !count || count > 80000000u || info.stride < size_t(info.width) * (f16 ? 8 : 4)) return -51;
    ThumbnailOutputPath output(env, path);
    if (!output.get()) return -55;
    std::vector<uint16_t> rgb(count * 3);
    {
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return -53;
        struct Unlock {
            JNIEnv* env;
            jobject bitmap;
            ~Unlock() { AndroidBitmap_unlockPixels(env, bitmap); }
        } unlock{env, bitmap};
        if (!pixels) return -53;
        hdr_parallel_pixels(info.height, hdr_pixel_jobs(count), [&](size_t begin, size_t end, unsigned) {
            for (size_t y = begin; y < end; ++y) {
                const auto* row = static_cast<const uint8_t*>(pixels) + y * info.stride;
                auto* destination = rgb.data() + y * info.width * 3;
                for (unsigned x = 0; x < info.width; ++x) {
                    if (f16) {
                        uint16_t source[4];
                        std::memcpy(source, row + size_t(x) * sizeof(source), sizeof(source));
                        for (unsigned c = 0; c < 3; ++c) {
                            const float code = half_to_float(source[c]);
                            destination[c] = uint16_t(std::lround((std::isfinite(code) ? std::clamp(code, 0.f, 1.f) : 0.f) * 65535.f));
                        }
                    } else {
                        uint32_t packed;
                        std::memcpy(&packed, row + size_t(x) * sizeof(packed), sizeof(packed));
                        for (unsigned c = 0; c < 3; ++c) {
                            const unsigned code = (packed >> (10 * c)) & 1023;
                            destination[c] = uint16_t((code * 65535u + 511) / 1023);
                        }
                    }
                    destination += 3;
                }
            }
        });
    }
    // Media3 delivers transfer-encoded HLG here. Keep its codes and gamut
    // rather than applying a second HDR display or transfer conversion.
    StillSourceColor color;
    color.bits = f16 ? 16 : 10;
    color.channels = 3;
    color.primaries = 9;
    color.transfer = 18;
    return encode_jxl_source(info.width, info.height, rgb.data(), true, color, output.get(), StillEncodeQuality(1));
} catch (...) {
    return -59;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeYuv10FrameJxl(
        JNIEnv* env, jclass,
        jobject yBuf, jint yRowStride, jint yPixelStride,
        jobject uBuf, jint uRowStride, jint uPixelStride,
        jobject vBuf, jint vRowStride, jint vPixelStride,
        jint cropLeft, jint cropTop, jint width, jint height,
        jboolean fullRange, jint transfer, jint rotationDegrees, jstring path) try {
    if (!yBuf || !uBuf || !vBuf || !path) return -51;
    if (width <= 0 || height <= 0 || cropLeft < 0 || cropTop < 0) return -51;
    if (yRowStride <= 0 || yPixelStride < 2 || uRowStride <= 0 || uPixelStride < 2 || vRowStride <= 0 || vPixelStride < 2) return -51;
    if (transfer != 16 && transfer != 18) return -51;
    const size_t count = size_t(width) * size_t(height);
    if (!count || count > 80000000u) return -51;

    const auto* yPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(yBuf));
    const auto* uPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(uBuf));
    const auto* vPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(vBuf));
    const jlong yCap = env->GetDirectBufferCapacity(yBuf);
    const jlong uCap = env->GetDirectBufferCapacity(uBuf);
    const jlong vCap = env->GetDirectBufferCapacity(vBuf);
    if (!yPtr || !uPtr || !vPtr || yCap <= 0 || uCap <= 0 || vCap <= 0) return -52;

    const int maxLx = cropLeft + width - 1;
    const int maxLy = cropTop + height - 1;
    const int cMinX = cropLeft / 2;
    const int cMinY = cropTop / 2;
    const int cMaxX = maxLx / 2;
    const int cMaxY = maxLy / 2;

    const size_t yNeed = size_t(maxLy) * size_t(yRowStride) + size_t(maxLx) * size_t(yPixelStride) + 2;
    const size_t uNeed = size_t(cMaxY) * size_t(uRowStride) + size_t(cMaxX) * size_t(uPixelStride) + 2;
    const size_t vNeed = size_t(cMaxY) * size_t(vRowStride) + size_t(cMaxX) * size_t(vPixelStride) + 2;
    if (size_t(yCap) < yNeed || size_t(uCap) < uNeed || size_t(vCap) < vNeed) return -52;

    ThumbnailOutputPath output(env, path);
    if (!output.get()) return -55;

    const int rot = ((rotationDegrees % 360) + 360) % 360;
    const int outW = (rot == 90 || rot == 270) ? height : width;
    const int outH = (rot == 90 || rot == 270) ? width : height;
    std::vector<uint16_t> rgb(count * 3);

    const auto readP010 = [](const uint8_t* base, int rowStride, int pixelStride, int x, int y) -> float {
        uint16_t raw;
        std::memcpy(&raw, base + size_t(y) * size_t(rowStride) + size_t(x) * size_t(pixelStride), sizeof(raw));
        return float(raw >> 6);
    };

    const bool full = fullRange != JNI_FALSE;
    const float yOff = full ? 0.f : 64.f;
    const float yScale = full ? (1.f / 1023.f) : (1.f / 876.f);
    const float cScale = full ? (1.f / 1023.f) : (1.f / 896.f);

    hdr_parallel_pixels(size_t(height), hdr_pixel_jobs(count), [&](size_t begin, size_t end, unsigned) {
        for (size_t y = begin; y < end; ++y) {
            const int ly = cropTop + int(y);
            const float fy = 0.5f * float(ly);
            const int cy0 = std::clamp(int(fy), cMinY, cMaxY);
            const int cy1 = std::min(cy0 + 1, cMaxY);
            const float wy = std::clamp(fy - float(cy0), 0.f, 1.f);
            for (int x = 0; x < width; ++x) {
                const int lx = cropLeft + x;
                const float fx = 0.5f * float(lx);
                const int cx0 = std::clamp(int(fx), cMinX, cMaxX);
                const int cx1 = std::min(cx0 + 1, cMaxX);
                const float wx = std::clamp(fx - float(cx0), 0.f, 1.f);

                const float y10 = readP010(yPtr, yRowStride, yPixelStride, lx, ly);
                const float u00 = readP010(uPtr, uRowStride, uPixelStride, cx0, cy0);
                const float u10 = readP010(uPtr, uRowStride, uPixelStride, cx1, cy0);
                const float u01 = readP010(uPtr, uRowStride, uPixelStride, cx0, cy1);
                const float u11 = readP010(uPtr, uRowStride, uPixelStride, cx1, cy1);
                const float uVal = (u00 * (1.f - wx) + u10 * wx) * (1.f - wy) + (u01 * (1.f - wx) + u11 * wx) * wy;

                const float v00 = readP010(vPtr, vRowStride, vPixelStride, cx0, cy0);
                const float v10 = readP010(vPtr, vRowStride, vPixelStride, cx1, cy0);
                const float v01 = readP010(vPtr, vRowStride, vPixelStride, cx0, cy1);
                const float v11 = readP010(vPtr, vRowStride, vPixelStride, cx1, cy1);
                const float vVal = (v00 * (1.f - wx) + v10 * wx) * (1.f - wy) + (v01 * (1.f - wx) + v11 * wx) * wy;

                const float Y = (y10 - yOff) * yScale;
                const float Cb = (uVal - 512.f) * cScale;
                const float Cr = (vVal - 512.f) * cScale;

                // Exact ITU-R BT.2020 NCL Y'CbCr -> R'G'B' (no transfer conversion).
                const float R = std::clamp(Y + 1.4746f * Cr, 0.f, 1.f);
                const float G = std::clamp(Y - 0.16455313f * Cb - 0.57135313f * Cr, 0.f, 1.f);
                const float B = std::clamp(Y + 1.8814f * Cb, 0.f, 1.f);

                int dx, dy;
                if (rot == 90) {
                    dx = height - 1 - int(y);
                    dy = x;
                } else if (rot == 180) {
                    dx = width - 1 - x;
                    dy = height - 1 - int(y);
                } else if (rot == 270) {
                    dx = int(y);
                    dy = width - 1 - x;
                } else {
                    dx = x;
                    dy = int(y);
                }
                auto* dst = rgb.data() + (size_t(dy) * size_t(outW) + size_t(dx)) * 3;
                dst[0] = uint16_t(std::lround(R * 65535.f));
                dst[1] = uint16_t(std::lround(G * 65535.f));
                dst[2] = uint16_t(std::lround(B * 65535.f));
            }
        }
    });

    StillSourceColor color;
    color.bits = 10;
    color.channels = 3;
    color.primaries = 9;
    color.transfer = transfer;
    return encode_jxl_source(outW, outH, rgb.data(), true, color, output.get(), StillEncodeQuality(1));
} catch (...) {
    return -59;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeNativeStillExport(JNIEnv* env, jclass, jobject jPixels,
                                                               jint width, jint height, jint format,
                                                               jint gamut, jint mode, jboolean premultiplied,
                                                               jstring jOut, jint sdr_offset, jint quality, jfloat custom_distance, jint custom_quality,
                                                               jint avif_depth, jboolean downsize_gain_map, jbyteArray jExif, jint source_bits, jboolean jxl_scrgb, jboolean srgb_clamp, jfloatArray tone_controls) try {
    std::vector<uint8_t> exif;
    if (jExif) {
        const jsize size = env->GetArrayLength(jExif);
        if (size <= 0 || size > 65527) return -52;
        exif.resize(size);
        env->GetByteArrayRegion(jExif, 0, size, reinterpret_cast<jbyte*>(exif.data()));
        if (env->ExceptionCheck()) return -52;
    }
    StillEncodeQuality encode_quality(quality, custom_distance, custom_quality, avif_depth,
                                      downsize_gain_map == JNI_TRUE);
    encode_quality.exif = exif.data();
    encode_quality.exif_size = exif.size();
    encode_quality.jxl_scrgb = jxl_scrgb == JNI_TRUE;
    encode_quality.srgb_clamp = srgb_clamp == JNI_TRUE;
    if(!read_tone_controls(env,tone_controls,encode_quality))return -52;
    encode_quality.source_bits = source_bits > 0 && source_bits <= 32 ? unsigned(source_bits) : 32;
    if (avif_depth != 10 && avif_depth != 12) return -52;
    if (!jPixels || !jOut || width <= 0 || height <= 0 || sdr_offset < 0 || quality < 0 || quality > 4 ||
        (quality == 4 && (!std::isfinite(custom_distance) || custom_distance < 0.f || custom_distance > 3.f ||
                          custom_quality < 1 || custom_quality > 100))) return -52;
    auto* pixels = static_cast<uint8_t*>(env->GetDirectBufferAddress(jPixels));
    const jlong length = env->GetDirectBufferCapacity(jPixels);
    if (!pixels || length <= 0 || (format && reinterpret_cast<uintptr_t>(pixels) % (format == 2 || format == 4 ? alignof(float) : alignof(uint16_t)))) return -53;
    const size_t count = size_t(width) * height;
    if (format < 0 || format > 4 || count > 80000000u) return -51;
    if (format == 2 && (premultiplied == JNI_TRUE || size_t(length) < count*16 ||
        (sdr_offset && (size_t(sdr_offset) != count*16 || size_t(length) - count*16 < count*16)))) return -51;
    ThumbnailOutputPath output_path(env, jOut);
    const char* out_path = output_path.get();
    if (!out_path) return -55;
    if (format == 3 || format == 4) {
        if ((mode != kExportJxl && mode != kExportJxlHdr) || premultiplied == JNI_TRUE || sdr_offset ||
            size_t(length) < count * (format == 3 ? 8u : 16u)) return -51;
        StillSourceColor color;
        color.bits = format == 3 ? 16 : 32;
        color.exponent_bits = format == 3 ? 5 : 8;
        color.primaries = 1;
        color.transfer = 8;
        color.intensity_target = 80.f;
        return encode_jxl_source(unsigned(width), unsigned(height), pixels, true, color, out_path, encode_quality);
    }
    // The synchronous caller exclusively owns this capture until encoding returns.
    const int rc = format == 2 ? encode_still_export_f32(reinterpret_cast<float*>(pixels),
        unsigned(width), unsigned(height), gamut, mode, out_path, encode_quality,
        sdr_offset ? reinterpret_cast<const float*>(pixels + sdr_offset) : nullptr) : encode_still_export(pixels, static_cast<size_t>(length),
                                       static_cast<unsigned>(width), static_cast<unsigned>(height),
                                       format == 1, gamut, mode, premultiplied == JNI_TRUE,
                                       out_path, static_cast<size_t>(sdr_offset), encode_quality, true);
    return rc;
} catch (...) {
    return -59;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeStillExport(JNIEnv* env, jclass, jbyteArray jPixels,
                                                           jint width, jint height, jboolean f16,
                                                           jint gamut, jint mode,
                                                           jboolean premultiplied, jstring jOut, jint sdr_offset,
                                                           jint quality, jfloat custom_distance, jint custom_quality, jint avif_depth, jboolean downsize_gain_map, jbyteArray jExif, jint source_bits, jboolean jxl_scrgb, jboolean srgb_clamp, jfloatArray tone_controls) {
    std::vector<uint8_t> exif;
    if (jExif) {
        const jsize size = env->GetArrayLength(jExif);
        if (size <= 0 || size > 65527) return -52;
        exif.resize(size);
        env->GetByteArrayRegion(jExif, 0, size, reinterpret_cast<jbyte*>(exif.data()));
        if (env->ExceptionCheck()) return -52;
    }
    StillEncodeQuality encode_quality(quality, custom_distance, custom_quality, avif_depth,
                                      downsize_gain_map == JNI_TRUE);
    encode_quality.exif = exif.data();
    encode_quality.exif_size = exif.size();
    encode_quality.jxl_scrgb = jxl_scrgb == JNI_TRUE;
    encode_quality.srgb_clamp = srgb_clamp == JNI_TRUE;
    if(!read_tone_controls(env,tone_controls,encode_quality))return -52;
    encode_quality.source_bits = source_bits > 0 && source_bits <= 32 ? unsigned(source_bits) : 32;
    if (avif_depth != 10 && avif_depth != 12) return -52;
    if (!jPixels || !jOut || width <= 0 || height <= 0 || sdr_offset < 0 || quality < 0 || quality > 4 ||
        (quality == 4 && (!std::isfinite(custom_distance) || custom_distance < 0.f || custom_distance > 3.f ||
                          custom_quality < 1 || custom_quality > 100))) return -52;
    const jsize len = env->GetArrayLength(jPixels);
    if (len <= 0) return -53;
    jbyte* bytes = env->GetByteArrayElements(jPixels, nullptr);
    if (!bytes) return -54;
    const char* out_path = env->GetStringUTFChars(jOut, nullptr);
    if (!out_path) {
        env->ReleaseByteArrayElements(jPixels, bytes, JNI_ABORT);
        return -55;
    }
    const int rc = encode_still_export(reinterpret_cast<const uint8_t*>(bytes),
                                       static_cast<size_t>(len), static_cast<unsigned>(width),
                                       static_cast<unsigned>(height), f16 == JNI_TRUE, gamut, mode,
                                       premultiplied == JNI_TRUE, out_path, static_cast<size_t>(sdr_offset),
                                       encode_quality);
    env->ReleaseStringUTFChars(jOut, out_path);
    env->ReleaseByteArrayElements(jPixels, bytes, JNI_ABORT);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrToUltraHdr(JNIEnv* env, jclass,
                                                              jstring jInput, jstring jOutput) {
    if (!jInput || !jOutput) return -10;
    const char* in_path = env->GetStringUTFChars(jInput, nullptr);
    const char* out_path = env->GetStringUTFChars(jOutput, nullptr);
    if (!in_path || !out_path) {
        if (in_path) env->ReleaseStringUTFChars(jInput, in_path);
        if (out_path) env->ReleaseStringUTFChars(jOutput, out_path);
        return -11;
    }

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    int rc = -20;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    if (decode_jxr_to_rgba_f16(in_path, rgba, w, h, &cg)) {
        // The reported gamut matches the applied ICC or untagged scRGB.
        rc = encode_linear_rgba_f16_to_uhdr(w, h, rgba.data(), out_path, cg);
    } else {
        rc = -21;
    }

    env->ReleaseStringUTFChars(jInput, in_path);
    env->ReleaseStringUTFChars(jOutput, out_path);
    return rc;
}

/**
 * SAF/local Okio path path: Kotlin already holds JXR bytes — no temp .jxr on disk.
 * Mirrors branch `hdr` HdrJxr.decode(bytes) → convert pipeline.
 */
extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrBytesToUltraHdr(JNIEnv* env, jclass,
                                                                   jbyteArray jInput,
                                                                   jstring jOutput) {
    if (!jInput || !jOutput) return -10;
    const jsize len = env->GetArrayLength(jInput);
    if (len <= 0) return -12;
    jbyte* bytes = env->GetByteArrayElements(jInput, nullptr);
    if (!bytes) return -13;
    // Own a native copy and release the Java array pin *before* decode/encode so
    // GetByteArrayElements' optional copy is not live for the whole F16 peak window.
    std::vector<uint8_t> compressed(static_cast<size_t>(len));
    memcpy(compressed.data(), bytes, static_cast<size_t>(len));
    env->ReleaseByteArrayElements(jInput, bytes, JNI_ABORT);
    bytes = nullptr;

    const char* out_path = env->GetStringUTFChars(jOutput, nullptr);
    if (!out_path) return -14;

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    int rc = -20;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    bool untagged_linear = false;
    if (decode_jxr_from_memory(compressed.data(), compressed.size(), rgba, w, h, true, &untagged_linear, &cg)) {
        if (untagged_linear) rebase_untagged_scrgb(rgba, w, h);
        // Compressed bitstream no longer needed during F16 encode.
        compressed.clear();
        compressed.shrink_to_fit();
        // The reported gamut matches the applied ICC or untagged scRGB.
        rc = encode_linear_rgba_f16_to_uhdr(w, h, rgba.data(), out_path, cg, 0.f);
    } else {
        rc = -21;
    }

    env->ReleaseStringUTFChars(jOutput, out_path);
    return rc;
}

/** Full-resolution convert with borrowed mapped/direct input. */
extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrBufferToUltraHdr(JNIEnv* env, jclass,
                                                                   jobject jInput,
                                                                   jstring jOutput) try {
    if (!jInput || !jOutput) return -10;
    const jlong len = env->GetDirectBufferCapacity(jInput);
    const auto* bytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jInput));
    if (!bytes || len <= 0) return -12;

    ThumbnailOutputPath outputPath(env, jOutput);
    const char* out_path = outputPath.get();
    if (!out_path) return -14;

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    int rc = -20;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    bool untagged_linear = false;
    if (decode_jxr_from_memory(bytes, static_cast<size_t>(len), rgba, w, h, true, &untagged_linear, &cg)) {
        if (untagged_linear) rebase_untagged_scrgb(rgba, w, h);
        // The reported gamut matches the applied ICC or untagged scRGB.
        rc = encode_linear_rgba_f16_to_uhdr(w, h, rgba.data(), out_path, cg, 0.f);
    } else {
        rc = -21;
    }

    return rc;
} catch (...) {
    return -30;
}

/** JXR → Ultra HDR with optional long-edge cap (0 = full res). Used for thumbs. */
extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrBytesToUltraHdrMaxEdge(
        JNIEnv* env, jclass, jbyteArray jInput, jstring jOutput, jint maxEdge) {
    if (!jInput || !jOutput) return -10;
    const jsize len = env->GetArrayLength(jInput);
    if (len <= 0) return -12;
    jbyte* bytes = env->GetByteArrayElements(jInput, nullptr);
    if (!bytes) return -13;
    std::vector<uint8_t> compressed(static_cast<size_t>(len));
    memcpy(compressed.data(), bytes, static_cast<size_t>(len));
    env->ReleaseByteArrayElements(jInput, bytes, JNI_ABORT);

    const char* out_path = env->GetStringUTFChars(jOutput, nullptr);
    if (!out_path) return -14;

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    int rc = -20;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    bool untagged_linear = false;
    if (decode_jxr_from_memory(compressed.data(), compressed.size(), rgba, w, h, true,
                               &untagged_linear, &cg, maxEdge > 0 ? static_cast<unsigned>(maxEdge) : 0)) {
        if (untagged_linear) rebase_untagged_scrgb(rgba, w, h);
        compressed.clear();
        compressed.shrink_to_fit();
        if (maxEdge > 0) {
            scale_rgba_f16_max_edge(rgba, w, h, static_cast<unsigned>(maxEdge));
        }
        // JXR thumbs: HDR from scanned peak (not format); capacity = content peak nits.
        const float peak = scan_scrgb_peak(rgba.data(), static_cast<size_t>(w) * h);
        const bool force_hdr = peak > 1.25f;
        rc = encode_linear_rgba_f16_to_uhdr(w, h, rgba.data(), out_path, cg,
                                           thumb_peak_nits_from_linear(peak), force_hdr);
    } else {
        rc = -21;
    }

    env->ReleaseStringUTFChars(jOutput, out_path);
    return rc;
}

/** File-backed thumbnail input avoids Java arrays and JNI compressed copies. */
extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrFdToUltraHdrMaxEdge(
        JNIEnv* env, jclass, jint fd, jstring jOutput, jint maxEdge) try {
    if (!jOutput || maxEdge <= 0) return -10;
    ThumbnailMappedInput input(fd);
    if (!input.data) return -101;  // Non-regular/unmappable provider: stage to a file.
    ThumbnailOutputPath outputPath(env, jOutput);
    const char* out_path = outputPath.get();
    if (!out_path) return -14;

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    int rc = -20;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    bool untagged_linear = false;
    if (decode_jxr_from_memory(input.data, input.size, rgba, w, h, true,
                               &untagged_linear, &cg, maxEdge > 0 ? static_cast<unsigned>(maxEdge) : 0)) {
        if (untagged_linear) rebase_untagged_scrgb(rgba, w, h);
        input.reset();
        if (maxEdge > 0) {
            scale_rgba_f16_max_edge(rgba, w, h, static_cast<unsigned>(maxEdge));
        }
        // JXR thumbs: HDR from scanned peak (not format); capacity = content peak nits.
        const float peak = scan_scrgb_peak(rgba.data(), static_cast<size_t>(w) * h);
        const bool force_hdr = peak > 1.25f;
        rc = encode_linear_rgba_f16_to_uhdr(w, h, rgba.data(), out_path, cg,
                                           thumb_peak_nits_from_linear(peak), force_hdr);
    } else {
        rc = -21;
    }

    return rc;
} catch (...) {
    // In particular, do not let std::bad_alloc terminate the process at JNI.
    return -30;
}

/**
 * Untagged linear scRGB → panel headroom, after [rebase_untagged_scrgb].
 *
 * Samples at or below half the panel ceiling stay on the rebased picture.
 * The top stop absorbs the tail that would still clip, in log space, so the
 * hottest channel lands on [panel_boost]. A cap at or below 1, or a peak that
 * already fits, leaves the frame alone.
 * Do not call this on the Ultra HDR encode path.
 */
void fit_untagged_jxr_highlights(std::vector<uint16_t>& rgba, unsigned w, unsigned h,
                                 float panel_boost) {
    if (!std::isfinite(panel_boost) || panel_boost <= 1.f || w == 0 || h == 0) return;
    float cap = panel_boost;
    if (cap > kMaxLinear) cap = kMaxLinear;
    const size_t npx = static_cast<size_t>(w) * h;
    if (rgba.size() < npx * 4) return;

    float peak = 1.f;
    for (size_t i = 0; i < npx; i++) {
        float a = half_to_float(rgba[i * 4 + 3]);
        if (!std::isfinite(a) || a <= 0.f) continue;
        const float m = fmax3(half_to_float(rgba[i * 4 + 0]), half_to_float(rgba[i * 4 + 1]),
                              half_to_float(rgba[i * 4 + 2]));
        if (std::isfinite(m) && m > peak) peak = m;
    }
    if (!(peak > cap)) return;
    // One stop under the ceiling. Starting the roll-off at 1 flattens the frame.
    float knee = cap * 0.5f;
    if (knee < 1.f) knee = 1.f;
    if (!(peak > knee)) return;
    const float denom = std::log2(peak / knee);
    const float gain = std::log2(cap / knee);
    if (!(denom > 0.f) || !(gain > 0.f)) return;

    for (size_t i = 0; i < npx; i++) {
        float r = half_to_float(rgba[i * 4 + 0]);
        float g = half_to_float(rgba[i * 4 + 1]);
        float b = half_to_float(rgba[i * 4 + 2]);
        const float m = fmax3(r, g, b);
        if (!std::isfinite(m) || m <= knee) continue;
        const float out = knee * std::exp2(std::log2(m / knee) / denom * gain);
        const float scale = out / m;
        r *= scale;
        g *= scale;
        b *= scale;
        rgba[i * 4 + 0] = float_to_half(r);
        rgba[i * 4 + 1] = float_to_half(g);
        rgba[i * 4 + 2] = float_to_half(b);
    }
    ALOGI("JXR direct highlight fit peak=%.3f knee=%.3f cap=%.3f %ux%u", peak, knee, cap, w, h);
}

/**
 * JXR → direct display pixels (skip UHDR JPEG).
 * outInfo int[≥6]: w, h, format, isHdr, gamut, transferCICP
 * outBoost float[1]: contentHdrBoost
 * advancedColor: WCG preserve + high bit depth
 * panelBoost: HDR/SDR ceiling for untagged linear highlights. ≤1 leaves them alone.
 * @return pixel bytes or null
 */
// Direct scRGB export uses original storage and the 80-nit unit. Reader captures
// never enter this path. Half sources avoid allocating a float32 intermediate.
static jbyteArray retain_jxr_scrgb(JNIEnv* env, const uint8_t* data, size_t size,
                                  jintArray info, jfloatArray boost, bool& handled) {
    handled = false;
    if (!export_pixels_preserve_scrgb() || env->GetArrayLength(info) < 7) return nullptr;
    unsigned w = 0, h = 0;
    int native_kind = 0;
    std::vector<uint16_t> half;
    const bool half_ok = decode_jxr_from_memory(data, size, half, w, h, false, nullptr,
        nullptr, 0, nullptr, &native_kind, true, true);
    handled = native_kind != 0;
    if (!handled) return nullptr;
    std::vector<float> full;
    const bool is_half = native_kind == 1;
    if (is_half ? !half_ok : !decode_jxr_from_memory(data, size, full, w, h, false, nullptr,
        nullptr, 0, nullptr, nullptr, true)) return nullptr;
    const jint meta[]{jint(w), jint(h), is_half ? 3 : 4, 1, 0, 8, is_half ? 16 : 32};
    const float headroom = 1.f; // Export does not use a display headroom scan.
    env->SetIntArrayRegion(info, 0, 7, meta);
    env->SetFloatArrayRegion(boost, 0, 1, &headroom);
    auto token = env->NewByteArray(0);
    if (!token || env->ExceptionCheck()) return nullptr;
    if (is_half ? !retain_reader_pixels(half) : !retain_reader_pixels(full)) return nullptr;
    return token;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJxrBytesToDirect(JNIEnv* env, jclass,
                                                                jbyteArray jInput, jint maxEdge,
                                                                jboolean advancedColor,
                                                                jfloat panelBoost,
                                                                jintArray jOutInfo,
                                                                jfloatArray jOutBoost,
                                                                jboolean exportBt2020) {
    if (!jInput || !jOutInfo || !jOutBoost) return nullptr;
    if (env->GetArrayLength(jOutInfo) < 6 || env->GetArrayLength(jOutBoost) < 1) return nullptr;
    const jsize len = env->GetArrayLength(jInput);
    if (len <= 0) return nullptr;
    jbyte* bytes = env->GetByteArrayElements(jInput, nullptr);
    if (!bytes) return nullptr;

    if (maxEdge <= 0 && export_pixels_preserve_scrgb()) {
        bool handled = false;
        auto result = retain_jxr_scrgb(env, reinterpret_cast<const uint8_t*>(bytes), size_t(len), jOutInfo, jOutBoost, handled);
        if (handled) {
            env->ReleaseByteArrayElements(jInput, bytes, JNI_ABORT);
            return result;
        }
    }

    if (export_pixels_float32() && maxEdge <= 0) {
        std::vector<float> linear;
        unsigned w = 0, h = 0;
        bool untagged = false;
        int depth = 0;
        uhdr_color_gamut_t cg = UHDR_CG_BT_709;
        jbyteArray result = nullptr;
        if (decode_jxr_from_memory(reinterpret_cast<const uint8_t*>(bytes), size_t(len), linear, w, h,
                                   false, &untagged, &cg, 0, &depth)) {
            if (untagged) {
                rebase_untagged_scrgb(linear, w, h, exportBt2020 == JNI_TRUE);
                if (exportBt2020 == JNI_TRUE) cg = UHDR_CG_BT_2100;
            }
            result = retain_export_f32(env, linear, w, h, cg, false, 0, jOutInfo, jOutBoost);
            if (result && env->GetArrayLength(jOutInfo) >= 7) env->SetIntArrayRegion(jOutInfo, 6, 1, &depth);
        }
        env->ReleaseByteArrayElements(jInput, bytes, JNI_ABORT);
        return result;
    }

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    jbyteArray result = nullptr;
    // Preserve transparency: do not composite onto black (UHDR convert paths do).
    bool untagged_linear = false;
    int source_depth = 0;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    if (decode_jxr_from_memory(reinterpret_cast<const uint8_t*>(bytes), static_cast<size_t>(len),
                               rgba, w, h, /*composite_alpha_on_black=*/false, &untagged_linear, &cg, 0, &source_depth)) {
        const DecodedImageInfo source{jint(w), jint(h), untagged_linear ? 1 : 0,
                                      untagged_linear ? 8 : 0, source_depth, untagged_linear};
        if (maxEdge > 0) {
            scale_rgba_f16_max_edge(rgba, w, h, static_cast<unsigned>(maxEdge));
        }
        // Rebase before the fit so the shoulder sees 203-nit units.
        if (untagged_linear) {
            const bool to_bt2020 = exportBt2020 == JNI_TRUE && export_pixels_capture();
            rebase_untagged_scrgb(rgba, w, h, to_bt2020);
            if (to_bt2020) cg = UHDR_CG_BT_2100;
            fit_untagged_jxr_highlights(rgba, w, h, panelBoost);
        }
        // Peak (and optional force) decides 8888 vs F16; float JXR often peaks > 1.25.
        // Embedded ICC has been transformed to the reported working gamut.
        result = pack_direct_to_jbyte_array(env, rgba, w, h, /*force_hdr=*/false, cg,
                                            advancedColor == JNI_TRUE, /*transfer_cicp=*/0, jOutInfo,
                                            jOutBoost);
        if (result) source.publish(env, jOutInfo);
        if (result && env->GetArrayLength(jOutInfo) >= 7) {
            const jint depth = source_depth;
            env->SetIntArrayRegion(jOutInfo, 6, 1, &depth);
        }
    }
    env->ReleaseByteArrayElements(jInput, bytes, JNI_ABORT);
    return result;
}

/** Direct/mapped compressed input; the caller owns its lifetime. */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJxrBufferToDirect(JNIEnv* env, jclass,
                                                                jobject jInput, jint maxEdge,
                                                                jboolean advancedColor,
                                                                jfloat panelBoost,
                                                                jintArray jOutInfo,
                                                                jfloatArray jOutBoost,
                                                                jboolean exportBt2020) try {
    if (!jInput || !jOutInfo || !jOutBoost) return nullptr;
    if (env->GetArrayLength(jOutInfo) < 6 || env->GetArrayLength(jOutBoost) < 1) return nullptr;
    const jlong len = env->GetDirectBufferCapacity(jInput);
    const auto* bytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jInput));
    if (!bytes || len <= 0) return nullptr;

    if (maxEdge <= 0 && export_pixels_preserve_scrgb()) {
        bool handled = false;
        auto result = retain_jxr_scrgb(env, bytes, size_t(len), jOutInfo, jOutBoost, handled);
        if (handled) return result;
    }

    if (export_pixels_float32() && maxEdge <= 0) {
        std::vector<float> linear;
        unsigned w = 0, h = 0;
        bool untagged = false;
        int depth = 0;
        uhdr_color_gamut_t cg = UHDR_CG_BT_709;
        jbyteArray result = nullptr;
        if (decode_jxr_from_memory(reinterpret_cast<const uint8_t*>(bytes), size_t(len), linear, w, h,
                                   false, &untagged, &cg, 0, &depth)) {
            if (untagged) {
                rebase_untagged_scrgb(linear, w, h, exportBt2020 == JNI_TRUE);
                if (exportBt2020 == JNI_TRUE) cg = UHDR_CG_BT_2100;
            }
            result = retain_export_f32(env, linear, w, h, cg, false, 0, jOutInfo, jOutBoost);
            if (result && env->GetArrayLength(jOutInfo) >= 7) env->SetIntArrayRegion(jOutInfo, 6, 1, &depth);
        }
        return result;
    }

    std::vector<uint16_t> rgba;
    unsigned w = 0, h = 0;
    jbyteArray result = nullptr;
    // Preserve transparency: do not composite onto black (UHDR convert paths do).
    bool untagged_linear = false;
    int source_depth = 0;
    uhdr_color_gamut_t cg = UHDR_CG_BT_709;
    if (decode_jxr_from_memory(reinterpret_cast<const uint8_t*>(bytes), static_cast<size_t>(len),
                               rgba, w, h, /*composite_alpha_on_black=*/false, &untagged_linear, &cg, 0, &source_depth)) {
        const DecodedImageInfo source{jint(w), jint(h), untagged_linear ? 1 : 0,
                                      untagged_linear ? 8 : 0, source_depth, untagged_linear};
        if (maxEdge > 0) {
            scale_rgba_f16_max_edge(rgba, w, h, static_cast<unsigned>(maxEdge));
        }
        // Rebase before the fit so the shoulder sees 203-nit units.
        if (untagged_linear) {
            const bool to_bt2020 = exportBt2020 == JNI_TRUE && export_pixels_capture();
            rebase_untagged_scrgb(rgba, w, h, to_bt2020);
            if (to_bt2020) cg = UHDR_CG_BT_2100;
            fit_untagged_jxr_highlights(rgba, w, h, panelBoost);
        }
        // Peak (and optional force) decides 8888 vs F16; float JXR often peaks > 1.25.
        // Embedded ICC has been transformed to the reported working gamut.
        result = pack_direct_to_jbyte_array(env, rgba, w, h, /*force_hdr=*/false, cg,
                                            advancedColor == JNI_TRUE, /*transfer_cicp=*/0, jOutInfo,
                                            jOutBoost);
        if (result) source.publish(env, jOutInfo);
        if (result && env->GetArrayLength(jOutInfo) >= 7) {
            const jint depth = source_depth;
            env->SetIntArrayRegion(jOutInfo, 6, 1, &depth);
        }
    }
    return result;
} catch (...) {
    return nullptr;
}
