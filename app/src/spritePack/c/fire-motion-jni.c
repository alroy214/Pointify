/* Local-only Expert fire ABI. Linked into the downloadable sprite runtime, not V2 hosting. */
#include <jni.h>
#include <stddef.h>
#include <stdint.h>

int pointify_fire_v1_subject(const char *, size_t);
int pointify_fire_v1_delays(int *, size_t);
int pointify_fire_v1(const uint8_t *, size_t, int, int, int, uint8_t *, size_t);

JNIEXPORT jbyteArray JNICALL
Java_com_alroy_pointify_designer_SpriteNative_flameMotion(
    JNIEnv *env, jobject receiver, jbyteArray source, jstring subject, jint x, jint y
) {
    (void)receiver;
    enum { CHANNELS = 4, BYTES = 18 * 18 * CHANNELS, FRAMES = 6 };
    if (!source || !subject || (*env)->GetArrayLength(env, source) != BYTES) return NULL;
    jsize length = (*env)->GetStringLength(env, subject);
    if (length != 4 && length != 5) return NULL;
    /* Modified UTF-8 can use three bytes per character. The ABI accepts exact ASCII only. */
    char text[5 * 3 + 1] = {0};
    (*env)->GetStringUTFRegion(env, subject, 0, length, text);
    if ((*env)->ExceptionCheck(env)) return NULL;
    for (int i = 0; i < length; i++) {
        if ((unsigned char)text[i] >= 128) return NULL;
    }
    int eligible = pointify_fire_v1_subject(text, (size_t)length);
    if (!eligible) return NULL;
    uint8_t src[BYTES], packet[FRAMES + FRAMES * BYTES];
    int timings[FRAMES];
    (*env)->GetByteArrayRegion(env, source, 0, BYTES, (jbyte *)src);
    if ((*env)->ExceptionCheck(env) ||
        pointify_fire_v1(src, sizeof(src), eligible, x, y, packet + FRAMES, FRAMES * BYTES) != FRAMES ||
        pointify_fire_v1_delays(timings, FRAMES) != FRAMES) return NULL;
    for (int i = 0; i < FRAMES; i++) packet[i] = (uint8_t)timings[i];
    jbyteArray result = (*env)->NewByteArray(env, sizeof(packet));
    if (result) (*env)->SetByteArrayRegion(env, result, 0, sizeof(packet), (const jbyte *)packet);
    return result;
}


