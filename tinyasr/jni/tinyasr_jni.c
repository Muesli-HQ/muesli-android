#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"
#include "tinylid.h"

/*
 * Thin JNI bridge over dkaraush/tinyasr (Apache-2.0) for com.phequals7.muesli.engine.TinyAsrNative.
 * Zero external dependencies; uses standard UTF-8 byte[] conversion to avoid ART Modified UTF-8
 * aborts on supplementary Unicode code points (emoji, rare CJK, etc.).
 */

typedef struct {
    tinyasr_models *models;
    TinylidModel *lid;
    int has_para;
    int threads;
} TinyAsrBundle;

static double monotonic_seconds(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0.0;
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

/* Pins the calling thread to the big/prime CPU cluster (per tinyasr.h recommendation).
 * Returns the number of big cores selected, or 0 if topology could not be read. */
static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max = 0;
    int big = 0;

    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) {
            break;
        }
        if (fscanf(f, "%d", &cap[n]) != 1) {
            cap[n] = 0;
        }
        fclose(f);
        if (cap[n] > max) {
            max = cap[n];
        }
    }

    if (n <= 0 || max <= 0) {
        return 0;
    }

    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof(set), &set);
    }
    return big;
}

static int clamp_threads(int n) {
    if (n < 1) return 1;
    if (n > 4) return 4;
    return n;
}

static jstring utf8_to_jstring(JNIEnv *env, const char *s) {
    if (s == NULL) {
        return NULL;
    }
    jsize len = (jsize)strlen(s);
    jbyteArray bytes = (*env)->NewByteArray(env, len);
    if (bytes == NULL) {
        return NULL;
    }
    if (len > 0) {
        (*env)->SetByteArrayRegion(env, bytes, 0, len, (const jbyte *)s);
    }
    jclass str_cls = (*env)->FindClass(env, "java/lang/String");
    jmethodID ctor = (*env)->GetMethodID(env, str_cls, "<init>", "([BLjava/lang/String;)V");
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    jstring result = (jstring)(*env)->NewObject(env, str_cls, ctor, bytes, charset);
    (*env)->DeleteLocalRef(env, charset);
    (*env)->DeleteLocalRef(env, str_cls);
    (*env)->DeleteLocalRef(env, bytes);
    return result;
}

/* Returns a heap-allocated NUL-terminated UTF-8 string (caller must free()), or NULL. */
static char *jstring_to_utf8_dup(JNIEnv *env, jstring s) {
    if (s == NULL) {
        return NULL;
    }
    jclass str_cls = (*env)->FindClass(env, "java/lang/String");
    jmethodID get_bytes = (*env)->GetMethodID(env, str_cls, "getBytes", "(Ljava/lang/String;)[B");
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    jbyteArray bytes = (jbyteArray)(*env)->CallObjectMethod(env, s, get_bytes, charset);
    (*env)->DeleteLocalRef(env, charset);
    (*env)->DeleteLocalRef(env, str_cls);
    if ((*env)->ExceptionCheck(env) || bytes == NULL) {
        (*env)->ExceptionClear(env);
        return NULL;
    }
    jsize len = (*env)->GetArrayLength(env, bytes);
    char *out = (char *)malloc((size_t)len + 1);
    if (out != NULL) {
        if (len > 0) {
            (*env)->GetByteArrayRegion(env, bytes, 0, len, (jbyte *)out);
        }
        out[len] = '\0';
    }
    (*env)->DeleteLocalRef(env, bytes);
    return out;
}

static void set_error_out(JNIEnv *env, jobjectArray error_out, const char *msg) {
    if (error_out == NULL || msg == NULL || msg[0] == '\0') {
        return;
    }
    if ((*env)->GetArrayLength(env, error_out) > 0) {
        jstring jmsg = utf8_to_jstring(env, msg);
        (*env)->SetObjectArrayElement(env, error_out, 0, jmsg);
        if (jmsg != NULL) {
            (*env)->DeleteLocalRef(env, jmsg);
        }
    }
}

static uint8_t *read_entire_file(const char *path, size_t *out_len) {
    if (path == NULL || path[0] == '\0') {
        return NULL;
    }
    FILE *f = fopen(path, "rb");
    if (f == NULL) {
        return NULL;
    }
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long size = ftell(f);
    if (size <= 0) {
        fclose(f);
        return NULL;
    }
    if (fseek(f, 0, SEEK_SET) != 0) {
        fclose(f);
        return NULL;
    }
    uint8_t *buf = (uint8_t *)malloc((size_t)size);
    if (buf == NULL) {
        fclose(f);
        return NULL;
    }
    size_t read = fread(buf, 1, (size_t)size, f);
    fclose(f);
    if (read != (size_t)size) {
        free(buf);
        return NULL;
    }
    *out_len = (size_t)size;
    return buf;
}

JNIEXPORT jint JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeVersion(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jint)tinyasr_version();
}

JNIEXPORT jint JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativePinToBigCores(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jint)pin_to_big_cores();
}

JNIEXPORT jlong JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeLoadModel(
    JNIEnv *env,
    jobject thiz,
    jstring j_asr_path,
    jstring j_vad_path,
    jstring j_para_path,
    jstring j_lid_path,
    jint requested_threads,
    jobjectArray error_out
) {
    (void)thiz;
    char *asr_path = jstring_to_utf8_dup(env, j_asr_path);
    char *vad_path = jstring_to_utf8_dup(env, j_vad_path);
    char *para_path = jstring_to_utf8_dup(env, j_para_path);
    char *lid_path = jstring_to_utf8_dup(env, j_lid_path);

    if (asr_path == NULL || vad_path == NULL) {
        set_error_out(env, error_out, "Missing ASR or VAD model path");
        free(asr_path);
        free(vad_path);
        free(para_path);
        free(lid_path);
        return 0;
    }

    char err[512];
    err[0] = '\0';
    tinyasr_models *models = tinyasr_load_file(asr_path, vad_path, err, sizeof(err));
    if (models == NULL) {
        set_error_out(env, error_out, err[0] ? err : "tinyasr_load_file failed");
        free(asr_path);
        free(vad_path);
        free(para_path);
        free(lid_path);
        return 0;
    }

    int threads;
    if (requested_threads > 0) {
        threads = clamp_threads((int)requested_threads);
    } else {
        int big = pin_to_big_cores();
        threads = clamp_threads(big > 0 ? big : 2);
    }
    tinyasr_set_threads(models, (uint32_t)threads);

    int has_para = 0;
    if (para_path != NULL && para_path[0] != '\0') {
        err[0] = '\0';
        if (tinyasr_set_para_file(models, para_path, err, sizeof(err)) == 1) {
            has_para = 1;
        }
    }

    TinylidModel *lid = NULL;
    if (lid_path != NULL && lid_path[0] != '\0') {
        size_t lid_len = 0;
        uint8_t *lid_buf = read_entire_file(lid_path, &lid_len);
        if (lid_buf != NULL) {
            lid = tinylid_load(lid_buf, lid_len);
            free(lid_buf);
            if (lid != NULL) {
                tinylid_set_threads(lid, (uint32_t)threads);
                size_t vad_len = 0;
                uint8_t *vad_buf = read_entire_file(vad_path, &vad_len);
                if (vad_buf != NULL) {
                    (void)tinylid_set_vad(lid, vad_buf, vad_len);
                    free(vad_buf);
                }
            }
        }
    }

    free(asr_path);
    free(vad_path);
    free(para_path);
    free(lid_path);

    if (tinyasr_lang_count(models) == 0) {
        if (lid != NULL) tinylid_free(lid);
        tinyasr_free(models);
        set_error_out(env, error_out, "Model file reports no languages");
        return 0;
    }

    TinyAsrBundle *bundle = (TinyAsrBundle *)calloc(1, sizeof(TinyAsrBundle));
    if (bundle == NULL) {
        if (lid != NULL) tinylid_free(lid);
        tinyasr_free(models);
        set_error_out(env, error_out, "Out of memory allocating TinyAsrBundle");
        return 0;
    }
    bundle->models = models;
    bundle->lid = lid;
    bundle->has_para = has_para;
    bundle->threads = threads;
    return (jlong)(uintptr_t)bundle;
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFreeModel(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    if (bundle == NULL) {
        return;
    }
    if (bundle->lid != NULL) {
        tinylid_free(bundle->lid);
    }
    if (bundle->models != NULL) {
        tinyasr_free(bundle->models);
    }
    free(bundle);
}

JNIEXPORT jint JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeChunkMs(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    return bundle ? (jint)tinyasr_chunk_ms(bundle->models) : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeHasPara(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    return (bundle && bundle->has_para) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeHasLid(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    return (bundle && bundle->lid != NULL) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeLanguages(JNIEnv *env, jobject thiz, jlong handle) {
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    jclass str_cls = (*env)->FindClass(env, "java/lang/String");
    if (bundle == NULL) {
        jobjectArray empty = (*env)->NewObjectArray(env, 0, str_cls, NULL);
        (*env)->DeleteLocalRef(env, str_cls);
        return empty;
    }
    uint32_t count = tinyasr_lang_count(bundle->models);
    jobjectArray arr = (*env)->NewObjectArray(env, (jsize)count, str_cls, NULL);
    (*env)->DeleteLocalRef(env, str_cls);
    if (arr == NULL) {
        return NULL;
    }
    for (uint32_t i = 0; i < count; i++) {
        const char *code = tinyasr_lang(bundle->models, i);
        if (code != NULL) {
            jstring jcode = utf8_to_jstring(env, code);
            (*env)->SetObjectArrayElement(env, arr, (jsize)i, jcode);
            if (jcode != NULL) {
                (*env)->DeleteLocalRef(env, jcode);
            }
        }
    }
    return arr;
}

JNIEXPORT jstring JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeDetectLanguage(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jfloatArray j_pcm,
    jint length,
    jstring j_candidates,
    jfloatArray j_prob_out
) {
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    if (bundle == NULL || bundle->lid == NULL || j_pcm == NULL || length <= 0) {
        return NULL;
    }
    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (length > arr_len) {
        length = arr_len;
    }
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return NULL;
    }
    char *candidates = jstring_to_utf8_dup(env, j_candidates);
    char lang_out[64];
    lang_out[0] = '\0';
    float prob = 0.0f;

    int32_t status = tinylid_detect(
        bundle->lid,
        pcm,
        (size_t)length,
        candidates,
        lang_out,
        sizeof(lang_out),
        &prob
    );

    free(candidates);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);

    if (j_prob_out != NULL && (*env)->GetArrayLength(env, j_prob_out) > 0) {
        (*env)->SetFloatArrayRegion(env, j_prob_out, 0, 1, &prob);
    }
    if (status == 1 && lang_out[0] != '\0') {
        return utf8_to_jstring(env, lang_out);
    }
    return NULL;
}

JNIEXPORT jlong JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeSessionNew(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jstring j_lang,
    jint beam,
    jboolean low_cpu,
    jobjectArray error_out
) {
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    if (bundle == NULL) {
        set_error_out(env, error_out, "Model handle is null");
        return 0;
    }
    char *lang = jstring_to_utf8_dup(env, j_lang);
    char err[512];
    err[0] = '\0';
    tinyasr_session *session = tinyasr_session_new(
        bundle->models,
        lang,
        monotonic_seconds,
        (uint32_t)(beam < 0 ? 0 : beam),
        low_cpu ? 1 : 0,
        err,
        sizeof(err)
    );
    free(lang);
    if (session == NULL) {
        set_error_out(env, error_out, err[0] ? err : "tinyasr_session_new failed");
        return 0;
    }
    return (jlong)(uintptr_t)session;
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeSessionSetContext(
    JNIEnv *env,
    jobject thiz,
    jlong session_handle,
    jstring j_title,
    jstring j_description,
    jstring j_caption,
    jfloat score
) {
    (void)thiz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
    if (session == NULL) {
        return;
    }
    char *title = jstring_to_utf8_dup(env, j_title);
    char *description = jstring_to_utf8_dup(env, j_description);
    char *caption = jstring_to_utf8_dup(env, j_caption);
    tinyasr_session_set_context(session, title, description, caption, score);
    free(title);
    free(description);
    free(caption);
}

JNIEXPORT jstring JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeSessionPush(
    JNIEnv *env,
    jobject thiz,
    jlong session_handle,
    jfloatArray j_pcm,
    jint offset,
    jint length
) {
    (void)thiz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
    if (session == NULL || j_pcm == NULL || offset < 0 || length <= 0) {
        return NULL;
    }
    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (offset >= arr_len) {
        return NULL;
    }
    if (offset + length > arr_len) {
        length = arr_len - offset;
    }
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return NULL;
    }
    const char *json = tinyasr_session_push(session, pcm + offset, (size_t)length);
    jstring result = json ? utf8_to_jstring(env, json) : NULL;
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env,
    jobject thiz,
    jlong session_handle
) {
    (void)thiz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
    if (session == NULL) {
        return NULL;
    }
    const char *json = tinyasr_session_finish(session);
    return json ? utf8_to_jstring(env, json) : NULL;
}

JNIEXPORT jstring JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeSessionLang(
    JNIEnv *env,
    jobject thiz,
    jlong session_handle
) {
    (void)thiz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
    if (session == NULL) {
        return NULL;
    }
    const char *lang = tinyasr_session_lang(session);
    return lang ? utf8_to_jstring(env, lang) : NULL;
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeSessionFree(
    JNIEnv *env,
    jobject thiz,
    jlong session_handle
) {
    (void)env;
    (void)thiz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_handle;
    if (session != NULL) {
        tinyasr_session_free(session);
    }
}

JNIEXPORT jlong JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileNew(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jstring j_lang,
    jint beam,
    jobjectArray error_out
) {
    (void)thiz;
    TinyAsrBundle *bundle = (TinyAsrBundle *)(uintptr_t)handle;
    if (bundle == NULL) {
        set_error_out(env, error_out, "Model handle is null");
        return 0;
    }
    char *lang = jstring_to_utf8_dup(env, j_lang);
    char err[512];
    err[0] = '\0';
    tinyasr_file *file = tinyasr_file_new(
        bundle->models,
        lang,
        (uint32_t)(beam < 0 ? 0 : beam),
        err,
        sizeof(err)
    );
    free(lang);
    if (file == NULL) {
        set_error_out(env, error_out, err[0] ? err : "tinyasr_file_new failed");
        return 0;
    }
    return (jlong)(uintptr_t)file;
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileSetContext(
    JNIEnv *env,
    jobject thiz,
    jlong file_handle,
    jstring j_title,
    jstring j_description,
    jstring j_caption,
    jfloat score
) {
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    if (file == NULL) {
        return;
    }
    char *title = jstring_to_utf8_dup(env, j_title);
    char *description = jstring_to_utf8_dup(env, j_description);
    char *caption = jstring_to_utf8_dup(env, j_caption);
    tinyasr_file_set_context(file, title, description, caption, score);
    free(title);
    free(description);
    free(caption);
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFilePush(
    JNIEnv *env,
    jobject thiz,
    jlong file_handle,
    jfloatArray j_pcm,
    jint offset,
    jint length
) {
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    if (file == NULL || j_pcm == NULL || offset < 0 || length <= 0) {
        return;
    }
    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (offset >= arr_len) {
        return;
    }
    if (offset + length > arr_len) {
        length = arr_len - offset;
    }
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return;
    }
    tinyasr_file_push(file, pcm + offset, (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileFinish(JNIEnv *env, jobject thiz, jlong file_handle) {
    (void)env;
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    if (file != NULL) {
        tinyasr_file_finish(file);
    }
}

JNIEXPORT jstring JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileNext(JNIEnv *env, jobject thiz, jlong file_handle) {
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    if (file == NULL) {
        return NULL;
    }
    const char *json = tinyasr_file_next(file);
    return json ? utf8_to_jstring(env, json) : NULL;
}

JNIEXPORT jfloat JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileProgress(JNIEnv *env, jobject thiz, jlong file_handle) {
    (void)env;
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    return file ? tinyasr_file_progress(file) : -1.0f;
}

JNIEXPORT jfloat JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFilePosition(JNIEnv *env, jobject thiz, jlong file_handle) {
    (void)env;
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    return file ? tinyasr_file_position(file) : -1.0f;
}

JNIEXPORT jstring JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileLang(JNIEnv *env, jobject thiz, jlong file_handle) {
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    if (file == NULL) {
        return NULL;
    }
    const char *lang = tinyasr_file_lang(file);
    return lang ? utf8_to_jstring(env, lang) : NULL;
}

JNIEXPORT void JNICALL
Java_com_phequals7_muesli_engine_TinyAsrNative_nativeFileFree(JNIEnv *env, jobject thiz, jlong file_handle) {
    (void)env;
    (void)thiz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_handle;
    if (file != NULL) {
        tinyasr_file_free(file);
    }
}
