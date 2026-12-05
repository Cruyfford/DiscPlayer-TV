#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include <dvdcss/dvdcss.h>

#include "dvdglue.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "discnative", __VA_ARGS__)

static JavaVM   *g_vm;
static jobject   g_scsi;
static jmethodID m_cmd;
static jmethodID m_read;
static dvdcss_t  g_h;
static int       g_key_start = -1;

static JNIEnv *env_get(void)
{
    JNIEnv *e = NULL;
    if ((*g_vm)->GetEnv(g_vm, (void **)&e, JNI_VERSION_1_6) != JNI_OK)
        (*g_vm)->AttachCurrentThread(g_vm, &e, NULL);
    return e;
}

static int cb_scsi(const uint8_t *cdb, int cdb_len, uint8_t *buf, int len, int dir)
{
    JNIEnv *e = env_get();
    if (!e || !g_scsi) return -1;

    jbyteArray jc = (*e)->NewByteArray(e, cdb_len);
    (*e)->SetByteArrayRegion(e, jc, 0, cdb_len, (const jbyte *)cdb);
    jbyteArray jb = NULL;
    if (len > 0) {
        jb = (*e)->NewByteArray(e, len);
        if (dir == GLUE_DIR_OUT)
            (*e)->SetByteArrayRegion(e, jb, 0, len, (const jbyte *)buf);
    }
    jint r = (*e)->CallIntMethod(e, g_scsi, m_cmd, jc, jb, len, dir);
    if ((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); r = -1; }
    if (r == 0 && dir == GLUE_DIR_IN && len > 0)
        (*e)->GetByteArrayRegion(e, jb, 0, len, (jbyte *)buf);
    (*e)->DeleteLocalRef(e, jc);
    if (jb) (*e)->DeleteLocalRef(e, jb);
    return r == 0 ? 0 : -1;
}

static int cb_read(long long lba, int count, uint8_t *buf)
{
    JNIEnv *e = env_get();
    if (!e || !g_scsi) return -1;
    jbyteArray jb = (*e)->NewByteArray(e, count * 2048);
    if (!jb) return -1;
    jint r = (*e)->CallIntMethod(e, g_scsi, m_read, (jlong)lba, count, jb);
    if ((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); r = -1; }
    if (r > 0) (*e)->GetByteArrayRegion(e, jb, 0, r * 2048, (jbyte *)buf);
    (*e)->DeleteLocalRef(e, jb);
    return r;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved)
{
    (void)reserved;
    g_vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_com_cruyfford_discplayer_DvdNative_nativeOpen(JNIEnv *env, jclass cls, jobject scsi)
{
    (void)cls;
    if (g_h) { dvdcss_close(g_h); g_h = NULL; }
    if (g_scsi) { (*env)->DeleteGlobalRef(env, g_scsi); g_scsi = NULL; }

    g_scsi = (*env)->NewGlobalRef(env, scsi);
    jclass c = (*env)->GetObjectClass(env, scsi);
    m_cmd  = (*env)->GetMethodID(env, c, "scsiCmd", "([B[BII)I");
    m_read = (*env)->GetMethodID(env, c, "readRaw", "(JI[B)I");
    if (!m_cmd || !m_read) return JNI_FALSE;

    dvdglue_set_callbacks(cb_scsi, cb_read);
    setenv("DVDCSS_CACHE", "off", 1);
    setenv("DVDCSS_VERBOSE", "0", 1);
    g_key_start = -1;
    g_h = dvdcss_open(DVDGLUE_DEVICE);
    LOGI("dvdcss_open -> %p scrambled=%d", (void *)g_h, g_h ? dvdcss_is_scrambled(g_h) : -1);
    return g_h ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_cruyfford_discplayer_DvdNative_nativeClose(JNIEnv *env, jclass cls)
{
    (void)cls;
    if (g_h) { dvdcss_close(g_h); g_h = NULL; }
    if (g_scsi) { (*env)->DeleteGlobalRef(env, g_scsi); g_scsi = NULL; }
    g_key_start = -1;
}

JNIEXPORT jboolean JNICALL
Java_com_cruyfford_discplayer_DvdNative_nativeIsScrambled(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return g_h && dvdcss_is_scrambled(g_h) ? JNI_TRUE : JNI_FALSE;
}

/* keyStart >= 0: first sector of the title (VOB set) whose key decrypts the data. */
JNIEXPORT jint JNICALL
Java_com_cruyfford_discplayer_DvdNative_nativeRead(JNIEnv *env, jclass cls, jlong lba,
                                                    jint count, jbyteArray out, jint keyStart)
{
    (void)cls;
    if (!g_h || count <= 0) return -1;
    if (keyStart >= 0 && keyStart != g_key_start) {
        dvdcss_seek(g_h, keyStart, DVDCSS_SEEK_KEY);
        g_key_start = keyStart;
    }
    if (dvdcss_seek(g_h, (int)lba, DVDCSS_NOFLAGS) < 0) return -1;
    uint8_t *buf = malloc((size_t)count * 2048);
    if (!buf) return -1;
    int n = dvdcss_read(g_h, buf, count, keyStart >= 0 ? DVDCSS_READ_DECRYPT : DVDCSS_NOFLAGS);
    if (n > 0) (*env)->SetByteArrayRegion(env, out, 0, n * 2048, (const jbyte *)buf);
    free(buf);
    return n;
}

JNIEXPORT jstring JNICALL
Java_com_cruyfford_discplayer_DvdNative_nativeError(JNIEnv *env, jclass cls)
{
    (void)cls;
    const char *msg = g_h ? dvdcss_error(g_h) : "not open";
    return (*env)->NewStringUTF(env, msg ? msg : "");
}
