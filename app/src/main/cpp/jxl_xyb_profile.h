#pragma once

#include "skcms.h"

// Return CICP primaries only when the embedded RGB transform can be replaced
// with D65 + sRGB transfer without changing the meaning of the source samples.
// Zero keeps the original ICC and the existing Modular path.
inline int jxl_xyb_primaries(const uint8_t* icc, size_t size) {
    skcms_ICCProfile profile{};
    if (!icc || !skcms_Parse(icc, size, &profile) ||
        profile.data_color_space != skcms_Signature_RGB || !profile.has_toXYZD50 ||
        !profile.has_trc || profile.has_A2B || profile.has_B2A ||
        !skcms_TRCs_AreApproximateInverse(&profile, skcms_sRGB_Inverse_TransferFunction())) return 0;

    const auto matches = [&](const skcms_ICCProfile& reference, int primaries) {
        if (profile.has_CICP && (profile.CICP.color_primaries != primaries ||
            profile.CICP.transfer_characteristics != 13 || profile.CICP.matrix_coefficients != 0 ||
            profile.CICP.video_full_range_flag != 1)) return false;
        return skcms_ApproximatelyEqualProfiles(&profile, &reference);
    };
    if (matches(*skcms_sRGB_profile(), 1)) return 1;
    skcms_ICCProfile p3 = *skcms_sRGB_profile();
    if (skcms_PrimariesToXYZD50(.68f, .32f, .265f, .69f, .15f, .06f, .3127f, .329f, &p3.toXYZD50) &&
        matches(p3, 12)) return 12;
    return 0;
}
