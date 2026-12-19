/*
 * Stub JNI for HDR convert suite when EHVIEWER_HDR_CODECS is off
 * (armeabi-v7a / 32-bit). Real implementations live in hdr_convert.cpp,
 * avif_hdr.cpp, jxl_hdr.cpp and are only linked for arm64-v8a + x86_64.
 *
 * Return codes: non-zero so Kotlin treats convert as failed without
 * UnsatisfiedLinkError.
 */
#include <jni.h>

namespace {

constexpr jint kUnsupportedAbi = -100;

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeHlgFrameJxl(JNIEnv*, jclass, jobject, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeYuv10FrameJxl(
        JNIEnv*, jclass, jobject, jint, jint, jobject, jint, jint, jobject, jint, jint,
        jint, jint, jint, jint, jboolean, jint, jint, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrToUltraHdr(JNIEnv*, jclass, jstring, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrBytesToUltraHdr(JNIEnv*, jclass, jbyteArray,
                                                                   jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrBytesToUltraHdrMaxEdge(JNIEnv*, jclass,
                                                                          jbyteArray, jstring,
                                                                          jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertAvifBytesToUltraHdr(JNIEnv*, jclass, jbyteArray,
                                                                    jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertAvifBytesToUltraHdrMaxEdge(JNIEnv*, jclass,
                                                                           jbyteArray, jstring,
                                                                           jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_probeAvifHdrKind(JNIEnv*, jclass, jbyteArray) {
    return 0;  // not AVIF / unsupported on this ABI
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxlBytesToUltraHdr(JNIEnv*, jclass, jbyteArray,
                                                                   jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxlBytesToUltraHdrMaxEdge(JNIEnv*, jclass,
                                                                          jbyteArray, jstring,
                                                                          jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJxrBytesToDirect(JNIEnv*, jclass, jbyteArray, jint,
                                                                jboolean, jfloat, jintArray,
                                                                jfloatArray, jboolean) {
    return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJpeg2000BytesToDirect(JNIEnv*, jclass, jbyteArray,
                                                                     jint, jboolean, jintArray,
                                                                     jfloatArray) {
    return nullptr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJpeg2000BytesToUltraHdr(JNIEnv*, jclass, jbyteArray,
                                                                        jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJpeg2000BytesToUltraHdrMaxEdge(
        JNIEnv*, jclass, jbyteArray, jstring, jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJxlBytesToDirect(JNIEnv*, jclass, jbyteArray, jint,
                                                                jboolean, jintArray, jfloatArray, jboolean, jobjectArray, jint) {
    return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeAvifBytesToDirect(JNIEnv*, jclass, jbyteArray, jint,
                                                                 jboolean, jintArray, jfloatArray, jobjectArray) {
    return nullptr;
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeHevcAnnexB(JNIEnv*, jclass, jbyteArray, jbyteArray, jintArray) {
    return nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_linearizeHeifIcc(JNIEnv*, jclass, jbyteArray, jbyteArray, jboolean) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeStillExport(JNIEnv*, jclass, jbyteArray, jint, jint,
                                                           jboolean, jint, jint, jboolean, jstring, jint, jint, jfloat, jint, jint, jboolean, jbyteArray, jint, jboolean, jboolean, jfloatArray) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertExportGamut(JNIEnv*, jclass, jobject, jint) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_probeStillExportSize(JNIEnv*, jclass, jstring, jint) {
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeNativeStillExport(JNIEnv*, jclass, jobject, jint, jint,
                                                             jint, jint, jint, jboolean, jstring, jint, jint, jfloat, jint, jint, jboolean, jbyteArray, jint, jboolean, jboolean, jfloatArray) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_transcodeJpegToJxl(JNIEnv*, jclass, jbyteArray, jstring, jboolean) {
    return -100;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrFdToUltraHdrMaxEdge(
        JNIEnv*, jclass, jint, jstring, jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxlFdToUltraHdrMaxEdge(
        JNIEnv*, jclass, jint, jstring, jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertAvifFdToUltraHdrMaxEdge(
        JNIEnv*, jclass, jint, jstring, jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJpeg2000FdToUltraHdrMaxEdge(
        JNIEnv*, jclass, jint, jstring, jint) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJxrBufferToDirect(
        JNIEnv*, jclass, jobject, jint, jboolean, jfloat, jintArray, jfloatArray, jboolean) {
    return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJxlBufferToDirect(
        JNIEnv*, jclass, jobject, jint, jboolean, jintArray, jfloatArray, jboolean, jobjectArray, jint) {
    return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeAvifBufferToDirect(
        JNIEnv*, jclass, jobject, jint, jboolean, jintArray, jfloatArray, jobjectArray) {
    return nullptr;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeAvifGainmap(
        JNIEnv*, jclass, jobject, jbyteArray, jint, jboolean, jintArray, jfloatArray) {
    return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeJpeg2000BufferToDirect(
        JNIEnv*, jclass, jobject, jint, jboolean, jintArray, jfloatArray) {
    return nullptr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxrBufferToUltraHdr(JNIEnv*, jclass, jobject, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJxlBufferToUltraHdr(JNIEnv*, jclass, jobject, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertAvifBufferToUltraHdr(JNIEnv*, jclass, jobject, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertJpeg2000BufferToUltraHdr(JNIEnv*, jclass, jobject, jstring) {
    return kUnsupportedAbi;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_probeAvifBufferHdrKind(JNIEnv*, jclass, jobject) { return 0; }

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_transcodeJpegBufferToJxl(JNIEnv*, jclass, jobject, jstring, jboolean) {
    return -100;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeHevcAnnexBBuffer(JNIEnv*, jclass, jbyteArray, jbyteArray, jintArray) { return nullptr; }
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_linearizeHeifIccBuffer(JNIEnv*, jclass, jobject, jbyteArray, jboolean) { return JNI_FALSE; }

extern "C" JNIEXPORT jfloat JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_renderHevcTileBuffer(JNIEnv*, jclass,
        jobject, jobject, jobject, jobject, jintArray, jfloatArray, jboolean, jint, jint, jint,
        jboolean, jboolean, jboolean, jboolean) { return -1.f; }

extern "C" JNIEXPORT jfloat JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodeAndRenderHevcGridBuffer(JNIEnv*, jclass,
        jobjectArray, jobjectArray, jintArray, jobject, jintArray, jfloatArray, jboolean, jboolean,
        jint, jint, jint, jboolean, jboolean, jboolean, jboolean) { return -1.f; }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_extractJxlExif(JNIEnv*, jclass, jobject) { return nullptr; }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_extractAvifExif(JNIEnv*, jclass, jobject) { return nullptr; }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_extractJxlExifInput(JNIEnv*, jclass, jobject) { return nullptr; }
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_extractAvifExifInput(JNIEnv*, jclass, jobject) { return nullptr; }

extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_convertSourceEncodedStill(
    JNIEnv*,jclass,jobject,jint,jint,jstring,jint,jfloat,jint,jint,jboolean,jboolean,jintArray,jboolean,jboolean) { return 0; }
extern "C" JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_encodeSourceRgb(
    JNIEnv*,jclass,jobject,jint,jint,jint,jint,jint,jbyteArray,jint,jint,jstring,jint,jfloat,jint,jint,jboolean,jbyteArray,
    jobject,jint,jint,jboolean,jfloatArray,jintArray,jboolean) { return -100; }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_decodePngRgbToDirect(
    JNIEnv*, jclass, jobject, jint, jint, jint, jint, jboolean, jintArray, jfloatArray) { return nullptr; }

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_toneMapReaderPixels(
        JNIEnv*, jclass, jbyteArray, jobject, jint, jint, jint, jint, jfloat, jfloat, jboolean, jfloatArray) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_jni_HdrConvertKt_packReaderSdrAnimation(
        JNIEnv*, jclass, jobject, jobject, jint, jboolean) { return JNI_FALSE; }
