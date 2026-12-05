#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "quickjs.h"

typedef struct {
    int64_t deadline_ns;
    int timed_out;
    JNIEnv *env;
    jobject host_callback;
    jmethodID host_call_mid;
} EvalState;

static int64_t monotonic_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
}

static int interrupt_handler(JSContext *ctx, void *opaque) {
    (void)ctx;
    EvalState *st = (EvalState *)opaque;
    if (st && monotonic_ns() > st->deadline_ns) {
        st->timed_out = 1;
        return 1;
    }
    return 0;
}

static JSValue js_host_call(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    EvalState *st = (EvalState *)JS_GetContextOpaque(ctx);
    if (!st || !st->env || !st->host_callback || !st->host_call_mid || argc < 1) {
        return JS_ThrowInternalError(ctx, "Host bridge unavailable");
    }
    const char *req_c = JS_ToCString(ctx, argv[0]);
    if (!req_c) {
        return JS_EXCEPTION;
    }
    jstring jreq = (*st->env)->NewStringUTF(st->env, req_c);
    JS_FreeCString(ctx, req_c);
    if (!jreq) {
        return JS_ThrowOutOfMemory(ctx);
    }
    jstring jresp = (jstring)(*st->env)->CallObjectMethod(st->env, st->host_callback, st->host_call_mid, jreq);
    (*st->env)->DeleteLocalRef(st->env, jreq);
    if ((*st->env)->ExceptionCheck(st->env)) {
        (*st->env)->ExceptionClear(st->env);
        return JS_ThrowInternalError(ctx, "Host call failed");
    }
    if (!jresp) {
        return JS_NewString(ctx, "{}");
    }
    const char *resp_c = (*st->env)->GetStringUTFChars(st->env, jresp, NULL);
    JSValue out = JS_NewString(ctx, resp_c ? resp_c : "{}");
    if (resp_c) {
        (*st->env)->ReleaseStringUTFChars(st->env, jresp, resp_c);
    }
    (*st->env)->DeleteLocalRef(st->env, jresp);
    return out;
}

static char *extract_exception_string(JSContext *ctx) {
    JSValue exc = JS_GetException(ctx);
    const char *str = JS_ToCString(ctx, exc);
    char *copy = strdup(str ? str : "JavaScript execution error");
    if (str) JS_FreeCString(ctx, str);
    JS_FreeValue(ctx, exc);
    return copy;
}

JNIEXPORT jstring JNICALL
Java_dev_tanzir_pocketserver_functions_QuickJsNative_nativeEvaluate(
        JNIEnv *env,
        jclass clazz,
        jstring jBootstrapScript,
        jstring jUserScript,
        jstring jRequestJson,
        jlong cpuLimitMs,
        jlong memoryLimitBytes,
        jobject hostCallback
) {
    const char *boot_c = (*env)->GetStringUTFChars(env, jBootstrapScript, NULL);
    const char *user_c = (*env)->GetStringUTFChars(env, jUserScript, NULL);
    const char *req_c = (*env)->GetStringUTFChars(env, jRequestJson, NULL);

    JSRuntime *rt = JS_NewRuntime();
    if (!rt) {
        (*env)->ReleaseStringUTFChars(env, jBootstrapScript, boot_c);
        (*env)->ReleaseStringUTFChars(env, jUserScript, user_c);
        (*env)->ReleaseStringUTFChars(env, jRequestJson, req_c);
        return (*env)->NewStringUTF(env, "{\"error\":\"Could not initialize QuickJS runtime\"}");
    }

    size_t mem_limit = memoryLimitBytes > 0 ? (size_t)memoryLimitBytes : (64U * 1024U * 1024U);
    JS_SetMemoryLimit(rt, mem_limit);
    JS_SetMaxStackSize(rt, 512U * 1024U);

    EvalState state;
    memset(&state, 0, sizeof(state));
    int64_t limit_ms = cpuLimitMs > 0 ? (int64_t)cpuLimitMs : 50LL;
    state.deadline_ns = monotonic_ns() + limit_ms * 1000000LL;
    state.env = env;
    state.host_callback = hostCallback;
    if (hostCallback != NULL) {
        jclass cbClass = (*env)->GetObjectClass(env, hostCallback);
        state.host_call_mid = (*env)->GetMethodID(env, cbClass, "call", "(Ljava/lang/String;)Ljava/lang/String;");
        (*env)->DeleteLocalRef(env, cbClass);
    }

    JS_SetInterruptHandler(rt, interrupt_handler, &state);
    JSContext *ctx = JS_NewContext(rt);
    JS_SetContextOpaque(ctx, &state);

    JSValue global = JS_GetGlobalObject(ctx);
    JS_SetPropertyStr(ctx, global, "__ps_host_call", JS_NewCFunction(ctx, js_host_call, "__ps_host_call", 1));
    JS_SetPropertyStr(ctx, global, "__ps_request_json", JS_NewString(ctx, req_c ? req_c : "{}"));
    JS_SetPropertyStr(ctx, global, "__ps_user_source", JS_NewString(ctx, user_c ? user_c : ""));
    JS_FreeValue(ctx, global);

    JSValue val = JS_Eval(ctx, boot_c, strlen(boot_c), "bootstrap.js", JS_EVAL_TYPE_GLOBAL);
    char *result_json = NULL;

    if (JS_IsException(val)) {
        char *err = extract_exception_string(ctx);
        result_json = (char *)malloc(strlen(err) + 64);
        if (result_json) {
            snprintf(result_json, strlen(err) + 64, "{\"error\":\"%s\"}",
                     state.timed_out ? "Function exceeded 50 ms CPU limit" : "Function evaluation error");
        }
        free(err);
    } else {
        // Drain pending promises/jobs up to the CPU deadline
        JSContext *job_ctx = NULL;
        while (JS_ExecutePendingJob(rt, &job_ctx) > 0) {
            if (state.timed_out) break;
        }
        if (state.timed_out) {
            result_json = strdup("{\"error\":\"Function exceeded 50 ms CPU limit\"}");
        } else {
            JSValue g = JS_GetGlobalObject(ctx);
            JSValue out = JS_GetPropertyStr(ctx, g, "__ps_result_json");
            const char *out_c = JS_IsString(out) ? JS_ToCString(ctx, out) : NULL;
            if (out_c) {
                result_json = strdup(out_c);
                JS_FreeCString(ctx, out_c);
            } else {
                result_json = strdup("{\"error\":\"Function returned no response\"}");
            }
            JS_FreeValue(ctx, out);
            JS_FreeValue(ctx, g);
        }
    }

    JS_FreeValue(ctx, val);
    JS_FreeContext(ctx);
    JS_FreeRuntime(rt);

    (*env)->ReleaseStringUTFChars(env, jBootstrapScript, boot_c);
    (*env)->ReleaseStringUTFChars(env, jUserScript, user_c);
    (*env)->ReleaseStringUTFChars(env, jRequestJson, req_c);

    jstring jOut = (*env)->NewStringUTF(env, result_json ? result_json : "{\"error\":\"Empty response\"}");
    free(result_json);
    return jOut;
}
