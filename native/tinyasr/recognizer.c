#include <jni.h>
#include <stdbool.h>
#include <stddef.h>

typedef struct Model Model;
typedef struct Stream Stream;
Model *salt_load(const char *path);
Stream *salt_begin(Model *model, const char *language, const jbyte *words, size_t length);
const jbyte *salt_push(Stream *stream, const float *pcm, size_t count, bool finish, size_t *size);
void salt_end(Stream *stream);
void salt_free(Model *model);

#define JNI(name) Java_app_salt_asr_TinyRecognizer_##name

JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *env, jclass cls, jstring path) {
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (!file) return 0;
    Model *model = salt_load(file);
    (*env)->ReleaseStringUTFChars(env, path, file);
    return (jlong)model;
}

JNIEXPORT jlong JNICALL JNI(begin)(JNIEnv *env, jclass cls, jlong model, jstring language, jbyteArray words) {
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    jsize n = (*env)->GetArrayLength(env, words);
    jbyte *csv = n ? (*env)->GetByteArrayElements(env, words, NULL) : NULL;
    Stream *stream = NULL;
    if (!n || csv) stream = salt_begin((Model *)model, lang, csv, n);
    if (csv) (*env)->ReleaseByteArrayElements(env, words, csv, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    return (jlong)stream;
}

JNIEXPORT jbyteArray JNICALL JNI(push)(JNIEnv *env, jclass cls, jlong stream, jfloatArray audio,
                                       jint offset, jint count, jboolean finish) {
    float pcm[4096];
    if (count < 0 || count > 4096) {
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalArgumentException"), "Invalid PCM length");
        return NULL;
    }
    (*env)->GetFloatArrayRegion(env, audio, offset, count, pcm);
    if ((*env)->ExceptionCheck(env)) return NULL;
    size_t size;
    const jbyte *text = salt_push((Stream *)stream, pcm, count, finish, &size);
    jbyteArray result = (*env)->NewByteArray(env, (jsize)size);
    if (result && size) (*env)->SetByteArrayRegion(env, result, 0, (jsize)size, text);
    return result;
}

JNIEXPORT void JNICALL JNI(end)(JNIEnv *env, jclass cls, jlong stream) {
    salt_end((Stream *)stream);
}

JNIEXPORT void JNICALL JNI(close)(JNIEnv *env, jclass cls, jlong model) {
    salt_free((Model *)model);
}
