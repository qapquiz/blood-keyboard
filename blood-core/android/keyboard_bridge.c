// C23 JNI bridge delivering Blood keyboard actions to Android InputMethodService.
#include <stddef.h>
#include <stdint.h>

#ifdef __ANDROID__
#include <android/log.h>
#include <jni.h>

#define KB_LOG_TAG "BloodKeyboard"

extern int32_t blood_android_register_view(uint64_t java_vm);

static JavaVM *g_kb_vm = NULL;
static jclass g_bridge_cls = NULL;
static jmethodID g_mid_commit = NULL;
static jmethodID g_mid_commit_swipe = NULL;
static jmethodID g_mid_replace_swipe = NULL;
static jmethodID g_mid_delete = NULL;
static jmethodID g_mid_delete_word = NULL;
static jmethodID g_mid_enter = NULL;
static jmethodID g_mid_switch_ime = NULL;
static jmethodID g_mid_haptic = NULL;

static JNIEnv *kb_get_env(bool *did_attach) {
    *did_attach = false;
    if (!g_kb_vm) return NULL;
    JNIEnv *env = NULL;
    jint rc = (*g_kb_vm)->GetEnv(g_kb_vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_OK) return env;
    if (rc == JNI_EDETACHED) {
        if ((*g_kb_vm)->AttachCurrentThread(g_kb_vm, &env, NULL) == JNI_OK) {
            *did_attach = true;
            return env;
        }
    }
    return NULL;
}

static void kb_release_env(bool did_attach) {
    if (did_attach && g_kb_vm) {
        (*g_kb_vm)->DetachCurrentThread(g_kb_vm);
    }
}

static void kb_clear_exc(JNIEnv *env, const char *where) {
    if ((*env)->ExceptionCheck(env)) {
        __android_log_print(ANDROID_LOG_ERROR, KB_LOG_TAG, "JNI exception in %s", where);
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

static void kb_call_bytes(jmethodID mid, const char *where, const uint8_t *ptr, size_t len) {
    if (!g_bridge_cls || !mid || !ptr || len == 0) return;
    bool attached = false;
    JNIEnv *env = kb_get_env(&attached);
    if (!env) return;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (arr) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)ptr);
        (*env)->CallStaticVoidMethod(env, g_bridge_cls, mid, arr);
        kb_clear_exc(env, where);
        (*env)->DeleteLocalRef(env, arr);
    }
    kb_release_env(attached);
}

int32_t blood_keyboard_jni_init(uint64_t java_vm) {
    int32_t view_rc = blood_android_register_view(java_vm);
    if (view_rc < 0) return view_rc;

    JavaVM *vm = (JavaVM *)(uintptr_t)java_vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;

    jclass local_cls = (*env)->FindClass(env, "com/bloodkeyboard/KeyboardBridge");
    if (!local_cls) {
        kb_clear_exc(env, "FindClass(KeyboardBridge)");
        return JNI_ERR;
    }

    jclass global_cls = (jclass)(*env)->NewGlobalRef(env, local_cls);
    (*env)->DeleteLocalRef(env, local_cls);
    if (!global_cls) return JNI_ERR;

    jmethodID m_commit = (*env)->GetStaticMethodID(env, global_cls, "onCommitText", "([B)V");
    jmethodID m_commit_swipe = (*env)->GetStaticMethodID(env, global_cls, "onCommitSwipedWord", "([B)V");
    jmethodID m_replace_swipe = (*env)->GetStaticMethodID(env, global_cls, "onReplaceSwipedWord", "([B)V");
    jmethodID m_delete = (*env)->GetStaticMethodID(env, global_cls, "onDeleteBackward", "(I)V");
    jmethodID m_delete_word = (*env)->GetStaticMethodID(env, global_cls, "onDeleteWordBackward", "()V");
    jmethodID m_enter = (*env)->GetStaticMethodID(env, global_cls, "onEnter", "()V");
    jmethodID m_switch = (*env)->GetStaticMethodID(env, global_cls, "onSwitchIme", "()V");
    jmethodID m_haptic = (*env)->GetStaticMethodID(env, global_cls, "onHaptic", "()V");
    if (!m_commit || !m_commit_swipe || !m_replace_swipe || !m_delete || !m_delete_word || !m_enter || !m_switch || !m_haptic) {
        kb_clear_exc(env, "GetStaticMethodID");
        (*env)->DeleteGlobalRef(env, global_cls);
        return JNI_ERR;
    }

    g_kb_vm = vm;
    g_bridge_cls = global_cls;
    g_mid_commit = m_commit;
    g_mid_commit_swipe = m_commit_swipe;
    g_mid_replace_swipe = m_replace_swipe;
    g_mid_delete = m_delete;
    g_mid_delete_word = m_delete_word;
    g_mid_enter = m_enter;
    g_mid_switch_ime = m_switch;
    g_mid_haptic = m_haptic;
    return view_rc;
}

void blood_ime_commit_text(const uint8_t *ptr, size_t len) {
    kb_call_bytes(g_mid_commit, "onCommitText", ptr, len);
}

void blood_ime_commit_swipe(const uint8_t *ptr, size_t len) {
    kb_call_bytes(g_mid_commit_swipe, "onCommitSwipedWord", ptr, len);
}

void blood_ime_replace_swipe(const uint8_t *ptr, size_t len) {
    kb_call_bytes(g_mid_replace_swipe, "onReplaceSwipedWord", ptr, len);
}

void blood_ime_delete_backward(int32_t count) {
    if (!g_bridge_cls || !g_mid_delete || count <= 0) return;
    bool attached = false;
    JNIEnv *env = kb_get_env(&attached);
    if (!env) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_delete, (jint)count);
    kb_clear_exc(env, "onDeleteBackward");
    kb_release_env(attached);
}

void blood_ime_delete_word_backward(void) {
    if (!g_bridge_cls || !g_mid_delete_word) return;
    bool attached = false;
    JNIEnv *env = kb_get_env(&attached);
    if (!env) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_delete_word);
    kb_clear_exc(env, "onDeleteWordBackward");
    kb_release_env(attached);
}

void blood_ime_enter(void) {
    if (!g_bridge_cls || !g_mid_enter) return;
    bool attached = false;
    JNIEnv *env = kb_get_env(&attached);
    if (!env) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_enter);
    kb_clear_exc(env, "onEnter");
    kb_release_env(attached);
}

void blood_ime_switch_ime(void) {
    if (!g_bridge_cls || !g_mid_switch_ime) return;
    bool attached = false;
    JNIEnv *env = kb_get_env(&attached);
    if (!env) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_switch_ime);
    kb_clear_exc(env, "onSwitchIme");
    kb_release_env(attached);
}

void blood_ime_haptic(void) {
    if (!g_bridge_cls || !g_mid_haptic) return;
    bool attached = false;
    JNIEnv *env = kb_get_env(&attached);
    if (!env) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_haptic);
    kb_clear_exc(env, "onHaptic");
    kb_release_env(attached);
}

#else
int32_t blood_keyboard_jni_init(uint64_t java_vm) { (void)java_vm; return 0; }
void blood_ime_commit_text(const uint8_t *ptr, size_t len) { (void)ptr; (void)len; }
void blood_ime_commit_swipe(const uint8_t *ptr, size_t len) { (void)ptr; (void)len; }
void blood_ime_replace_swipe(const uint8_t *ptr, size_t len) { (void)ptr; (void)len; }
void blood_ime_delete_backward(int32_t count) { (void)count; }
void blood_ime_delete_word_backward(void) {}
void blood_ime_enter(void) {}
void blood_ime_switch_ime(void) {}
void blood_ime_haptic(void) {}
#endif
