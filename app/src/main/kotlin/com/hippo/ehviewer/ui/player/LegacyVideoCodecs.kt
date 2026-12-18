package com.hippo.ehviewer.ui.player

// Decoder names are avcodec_find_decoder_by_name keys, which can differ from ffprobe names.
internal fun legacyVideoDecoder(tag: String): String? = when (tag.uppercase()) {
    "FLV1", "S263" -> "flv"
    "VP6F", "FLV4" -> "vp6f"
    "WMV1" -> "wmv1"
    "WMV2" -> "wmv2"
    "WMV3" -> "wmv3"
    "WVC1", "VC-1", "WMVA" -> "vc1"
    "MPG4", "MP41" -> "msmpeg4v1"
    "MP42", "DIV2" -> "msmpeg4v2"
    "MP43", "MPG3", "DVX3", "DIV3", "DIV4", "DIV5", "DIV6", "3IVD" -> "msmpeg4"
    "DIVX", "DX50", "XVID", "3IV2", "FMP4", "MP4V" -> "mpeg4"
    "MJPG", "JPEG", "MJPA", "DMB1" -> "mjpeg"
    "MJPB" -> "mjpegb"
    "H264", "X264" -> "h264"
    "H263", "X263", "T263", "L263", "U263" -> "h263"
    "MPG1", "MP1V", "M1V ", "M1V1", "MPEG" -> "mpeg1video"
    "MPG2", "MP2V", "M2V1" -> "mpeg2video"
    "DVSD", "DVHD", "DVSL", "DV25", "DV50" -> "dvvideo"
    "RV40" -> "rv40"
    else -> null
}

internal fun matroskaSoftwareVideo(id: String?, data: ByteArray?): Pair<String, ByteArray?>? = when (id) {
    "V_THEORA" -> data?.let { "theora" to it }
    "V_MPEG4/MS/V3" -> "msmpeg4" to data
    "V_MPEG1" -> "mpeg1video" to data
    "V_REAL/RV10", "V_REAL/RV20", "V_REAL/RV30", "V_REAL/RV40" ->
        data?.takeIf { it.size >= 26 }?.let { id.takeLast(4).lowercase() to it.copyOfRange(26, it.size) }
    "V_MS/VFW/FOURCC" -> {
        // BITMAPINFOHEADER stores biCompression at byte 16. Only its trailing
        // codec data belongs in FFmpeg's extradata.
        if (data == null || data.size < 40) {
            null
        } else {
            val tag = String(data, 16, 4, Charsets.US_ASCII)
            legacyVideoDecoder(tag)?.let { it to data.copyOfRange(40, data.size) }
        }
    }
    else -> null
}
