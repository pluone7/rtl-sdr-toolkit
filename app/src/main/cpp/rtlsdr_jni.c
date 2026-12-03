#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <android/log.h>
#include "rtl-sdr.h"

#define TAG "RtlSdrJni"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#define JF(name) Java_com_pluone7_rtlsdrtoolkit_usb_RtlSdrNative_##name
#define DEV(h) ((rtlsdr_dev_t *)(intptr_t)(h))

JNIEXPORT jlong JNICALL JF(open)(JNIEnv *env, jobject thiz, jint fd) {
    rtlsdr_dev_t *dev = NULL;
    int r = rtlsdr_open_fd(&dev, fd);
    if (r < 0) { LOGE("rtlsdr_open_fd failed: %d", r); return 0; }
    return (jlong)(intptr_t)dev;
}

JNIEXPORT void JNICALL JF(close)(JNIEnv *env, jobject thiz, jlong h) {
    if (h) rtlsdr_close(DEV(h));
}

JNIEXPORT jint JNICALL JF(setCenterFreq)(JNIEnv *env, jobject thiz, jlong h, jlong hz) {
    return rtlsdr_set_center_freq(DEV(h), (uint32_t)hz);
}
JNIEXPORT jlong JNICALL JF(getCenterFreq)(JNIEnv *env, jobject thiz, jlong h) {
    return (jlong)rtlsdr_get_center_freq(DEV(h));
}
JNIEXPORT jint JNICALL JF(setSampleRate)(JNIEnv *env, jobject thiz, jlong h, jint sr) {
    return rtlsdr_set_sample_rate(DEV(h), (uint32_t)sr);
}
JNIEXPORT jint JNICALL JF(setTunerGainMode)(JNIEnv *env, jobject thiz, jlong h, jint manual) {
    return rtlsdr_set_tuner_gain_mode(DEV(h), manual);
}
JNIEXPORT jint JNICALL JF(setTunerGain)(JNIEnv *env, jobject thiz, jlong h, jint tenthsDb) {
    return rtlsdr_set_tuner_gain(DEV(h), tenthsDb);
}
JNIEXPORT jint JNICALL JF(setAgcMode)(JNIEnv *env, jobject thiz, jlong h, jint on) {
    return rtlsdr_set_agc_mode(DEV(h), on);
}
JNIEXPORT jint JNICALL JF(setFreqCorrection)(JNIEnv *env, jobject thiz, jlong h, jint ppm) {
    return rtlsdr_set_freq_correction(DEV(h), ppm);
}
JNIEXPORT jint JNICALL JF(setDirectSampling)(JNIEnv *env, jobject thiz, jlong h, jint mode) {
    return rtlsdr_set_direct_sampling(DEV(h), mode);
}
JNIEXPORT jint JNICALL JF(setBiasTee)(JNIEnv *env, jobject thiz, jlong h, jint on) {
    return rtlsdr_set_bias_tee(DEV(h), on);
}
JNIEXPORT jint JNICALL JF(getTunerType)(JNIEnv *env, jobject thiz, jlong h) {
    return rtlsdr_get_tuner_type(DEV(h));
}
JNIEXPORT jintArray JNICALL JF(getTunerGains)(JNIEnv *env, jobject thiz, jlong h) {
    int n = rtlsdr_get_tuner_gains(DEV(h), NULL);
    if (n <= 0) return (*env)->NewIntArray(env, 0);
    int *g = malloc(sizeof(int) * n);
    rtlsdr_get_tuner_gains(DEV(h), g);
    jintArray out = (*env)->NewIntArray(env, n);
    (*env)->SetIntArrayRegion(env, out, 0, n, g);
    free(g);
    return out;
}
JNIEXPORT jint JNICALL JF(resetBuffer)(JNIEnv *env, jobject thiz, jlong h) {
    return rtlsdr_reset_buffer(DEV(h));
}
/* Blocking read of raw unsigned-8-bit IQ. Returns bytes read or negative error. */
JNIEXPORT jint JNICALL JF(readSync)(JNIEnv *env, jobject thiz, jlong h, jbyteArray buf, jint len) {
    jbyte *p = (*env)->GetByteArrayElements(env, buf, NULL);
    int got = 0;
    int r = rtlsdr_read_sync(DEV(h), p, len, &got);
    (*env)->ReleaseByteArrayElements(env, buf, p, 0);
    return r < 0 ? r : got;
}
