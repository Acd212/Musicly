#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include "lame.h"

JNIEXPORT jlong JNICALL
Java_com_alvaro_musicly_data_download_LameEncoder_nativeInit(
        JNIEnv *env, jobject thiz, jint sampleRate, jint channels, jint bitrateKbps) {
    (void) env;
    (void) thiz;
    lame_t gfp = lame_init();
    if (gfp == NULL) return 0;

    lame_set_in_samplerate(gfp, sampleRate);
    lame_set_out_samplerate(gfp, sampleRate);
    lame_set_num_channels(gfp, channels);
    lame_set_mode(gfp, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_brate(gfp, bitrateKbps);
    lame_set_VBR(gfp, vbr_off);
    lame_set_quality(gfp, 2);

    if (lame_init_params(gfp) < 0) {
        lame_close(gfp);
        return 0;
    }
    return (jlong) (intptr_t) gfp;
}

JNIEXPORT jint JNICALL
Java_com_alvaro_musicly_data_download_LameEncoder_nativeEncode(
        JNIEnv *env, jobject thiz, jlong handle, jshortArray pcm, jint samplesPerChannel,
        jbyteArray out) {
    (void) thiz;
    lame_t gfp = (lame_t) (intptr_t) handle;
    if (gfp == NULL || pcm == NULL || out == NULL) return -1;

    jshort *pcmPtr = (*env)->GetShortArrayElements(env, pcm, NULL);
    jbyte *outPtr = (*env)->GetByteArrayElements(env, out, NULL);
    if (pcmPtr == NULL || outPtr == NULL) {
        if (pcmPtr != NULL) (*env)->ReleaseShortArrayElements(env, pcm, pcmPtr, JNI_ABORT);
        if (outPtr != NULL) (*env)->ReleaseByteArrayElements(env, out, outPtr, JNI_ABORT);
        return -1;
    }
    jsize outCapacity = (*env)->GetArrayLength(env, out);

    int written;
    if (lame_get_num_channels(gfp) == 1) {
        written = lame_encode_buffer(gfp, pcmPtr, pcmPtr, samplesPerChannel,
                                     (unsigned char *) outPtr, outCapacity);
    } else {
        written = lame_encode_buffer_interleaved(gfp, pcmPtr, samplesPerChannel,
                                                (unsigned char *) outPtr, outCapacity);
    }

    (*env)->ReleaseShortArrayElements(env, pcm, pcmPtr, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, out, outPtr, 0);
    return written;
}

JNIEXPORT jint JNICALL
Java_com_alvaro_musicly_data_download_LameEncoder_nativeFlush(
        JNIEnv *env, jobject thiz, jlong handle, jbyteArray out) {
    (void) thiz;
    lame_t gfp = (lame_t) (intptr_t) handle;
    if (gfp == NULL || out == NULL) return -1;

    jbyte *outPtr = (*env)->GetByteArrayElements(env, out, NULL);
    if (outPtr == NULL) return -1;
    jsize outCapacity = (*env)->GetArrayLength(env, out);

    int written = lame_encode_flush(gfp, (unsigned char *) outPtr, outCapacity);
    (*env)->ReleaseByteArrayElements(env, out, outPtr, 0);
    return written;
}

JNIEXPORT void JNICALL
Java_com_alvaro_musicly_data_download_LameEncoder_nativeClose(
        JNIEnv *env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    lame_t gfp = (lame_t) (intptr_t) handle;
    if (gfp != NULL) lame_close(gfp);
}
