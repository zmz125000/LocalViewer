#include <jni.h>
#include <stdlib.h>

extern char* alistStart(char* dataDir, char* host, int port, char* adminPassword, char* storageKey);
extern char* alistStop(void);
extern int alistIsRunning(void);
extern int alistGetPort(void);
extern char* alistGetVersion(void);

static jstring cstrToJstring(JNIEnv* env, char* s) {
    if (s == NULL) {
        return (*env)->NewStringUTF(env, "");
    }
    jstring result = (*env)->NewStringUTF(env, s);
    free(s);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_hippo_ehviewer_alist_AlistJni_start(
    JNIEnv* env,
    jobject thiz,
    jstring jDataDir,
    jstring jHost,
    jint jPort,
    jstring jAdminPassword,
    jstring jStorageKey
) {
    (void)thiz;
    const char* dataDir = jDataDir ? (*env)->GetStringUTFChars(env, jDataDir, NULL) : "";
    const char* host = jHost ? (*env)->GetStringUTFChars(env, jHost, NULL) : "127.0.0.1";
    const char* adminPassword = jAdminPassword ? (*env)->GetStringUTFChars(env, jAdminPassword, NULL) : "";

    const char* storageKey = (*env)->GetStringUTFChars(env, jStorageKey, NULL);
    char* err = alistStart((char*)dataDir, (char*)host, (int)jPort, (char*)adminPassword, (char*)storageKey);
    (*env)->ReleaseStringUTFChars(env, jStorageKey, storageKey);

    if (jDataDir) (*env)->ReleaseStringUTFChars(env, jDataDir, dataDir);
    if (jHost) (*env)->ReleaseStringUTFChars(env, jHost, host);
    if (jAdminPassword) (*env)->ReleaseStringUTFChars(env, jAdminPassword, adminPassword);

    return cstrToJstring(env, err);
}

JNIEXPORT jstring JNICALL
Java_com_hippo_ehviewer_alist_AlistJni_stop(JNIEnv* env, jobject thiz) {
    (void)thiz;
    return cstrToJstring(env, alistStop());
}

JNIEXPORT jboolean JNICALL
Java_com_hippo_ehviewer_alist_AlistJni_isRunning(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return alistIsRunning() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_hippo_ehviewer_alist_AlistJni_getPort(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jint)alistGetPort();
}

JNIEXPORT jstring JNICALL
Java_com_hippo_ehviewer_alist_AlistJni_getVersion(JNIEnv* env, jobject thiz) {
    (void)thiz;
    return cstrToJstring(env, alistGetVersion());
}
