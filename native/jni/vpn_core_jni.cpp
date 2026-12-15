#include "jni/adb_core_jni.hpp"
#include "jni/ipc_codec_jni.hpp"

#include <jni.h>
#include <pthread.h>

#include <cstddef>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <new>
#include <vector>

extern "C" {
using GbProtectSocketCallback = bool (*)(void*, std::int32_t);
using GbResolveOwnerUidCallback = std::int32_t (*)(void*,
                                                   std::uint8_t,
                                                   const std::uint8_t*,
                                                   std::size_t,
                                                   std::uint16_t,
                                                   const std::uint8_t*,
                                                   std::size_t,
                                                   std::uint16_t);
using GbEngineFailureCallback = void (*)(void*, std::int32_t);

void* gb_vpn_engine_start(std::int32_t source_fd,
                          std::uint8_t mode,
                          std::uint16_t mtu,
                          const std::uint8_t* ipv4_ptr,
                          const std::uint8_t* ipv6_ptr,
                          void* context,
                          GbProtectSocketCallback protect_cb,
                          GbResolveOwnerUidCallback resolve_uid_cb,
                          GbEngineFailureCallback failure_cb) noexcept;
void gb_vpn_engine_stop(void* handle) noexcept;
bool gb_vpn_engine_is_running(const void* handle) noexcept;
bool gb_vpn_engine_read_metrics(const void* handle,
                                std::uint64_t* output,
                                std::size_t capacity) noexcept;
std::int32_t gb_vpn_engine_update_policies(const void* handle,
                                           const std::int32_t* uids_ptr,
                                           const std::uint8_t* policies_ptr,
                                           const std::uint32_t* rates_ptr,
                                           std::size_t count) noexcept;
std::int32_t gb_vpn_engine_update_dns(const void* handle,
                                      bool enabled,
                                      const std::uint8_t* domains_ptr,
                                      std::size_t domains_len) noexcept;
bool gb_vpn_engine_update_underlay(const void* handle,
                                   bool has_network,
                                   std::uint64_t network_handle,
                                   std::int32_t observed_mtu,
                                   bool validated,
                                   bool dscp_opt_in) noexcept;
}

namespace {

constexpr std::size_t kEngineMetricsCount = 15;

std::once_flag gDetachKeyOnce;
pthread_key_t gDetachKey{};
bool gDetachKeyReady = false;

void detachJniThreadOnExit(void* arg) noexcept {
    auto* vm = static_cast<JavaVM*>(arg);
    if (vm != nullptr) {
        static_cast<void>(vm->DetachCurrentThread());
    }
}

void ensureDetachKey() noexcept {
    std::call_once(gDetachKeyOnce, [] {
        gDetachKeyReady = (::pthread_key_create(&gDetachKey, detachJniThreadOnExit) == 0);
    });
}

JNIEnv* attachOrGetEnv(JavaVM* vm) noexcept {
    if (vm == nullptr) return nullptr;
    JNIEnv* env = nullptr;
    const jint state = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (state == JNI_OK) return env;
    if (state != JNI_EDETACHED) return nullptr;
    ensureDetachKey();
    if (!gDetachKeyReady) return nullptr;
    if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK || env == nullptr) {
        return nullptr;
    }
    static_cast<void>(::pthread_setspecific(gDetachKey, vm));
    return env;
}

struct JniEngineContext {
    JavaVM* vm{};
    jobject hostBridge{};
    jmethodID protectMethod{};
    jmethodID resolveUidMethod{};
    jmethodID failureMethod{};
};

struct JniEngineHandle {
    void* rustHandle{};
    JniEngineContext* context{};
};

bool onEngineProtectSocket(void* opaque, std::int32_t fd) noexcept {
    auto* context = static_cast<JniEngineContext*>(opaque);
    if (context == nullptr || context->hostBridge == nullptr ||
        context->protectMethod == nullptr || fd < 0) {
        return false;
    }
    JNIEnv* env = attachOrGetEnv(context->vm);
    if (env == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(
        context->hostBridge, context->protectMethod, static_cast<jint>(fd));
    const bool exceptional = env->ExceptionCheck();
    if (exceptional) env->ExceptionClear();
    return !exceptional && ok == JNI_TRUE;
}

std::int32_t onEngineResolveOwnerUid(void* opaque,
                                     std::uint8_t protocol,
                                     const std::uint8_t* srcIp,
                                     std::size_t srcLen,
                                     std::uint16_t srcPort,
                                     const std::uint8_t* dstIp,
                                     std::size_t dstLen,
                                     std::uint16_t dstPort) noexcept {
    auto* context = static_cast<JniEngineContext*>(opaque);
    if (context == nullptr || context->hostBridge == nullptr ||
        context->resolveUidMethod == nullptr ||
        srcIp == nullptr || dstIp == nullptr ||
        (srcLen != 4 && srcLen != 16) || srcLen != dstLen) {
        return -1;
    }
    JNIEnv* env = attachOrGetEnv(context->vm);
    if (env == nullptr) return -1;

    const auto ipLen = static_cast<jsize>(srcLen);
    jbyteArray srcArray = env->NewByteArray(ipLen);
    jbyteArray dstArray = env->NewByteArray(ipLen);
    if (srcArray == nullptr || dstArray == nullptr) {
        if (srcArray != nullptr) env->DeleteLocalRef(srcArray);
        if (dstArray != nullptr) env->DeleteLocalRef(dstArray);
        if (env->ExceptionCheck()) env->ExceptionClear();
        return -1;
    }
    env->SetByteArrayRegion(srcArray, 0, ipLen, reinterpret_cast<const jbyte*>(srcIp));
    env->SetByteArrayRegion(dstArray, 0, ipLen, reinterpret_cast<const jbyte*>(dstIp));

    const jint uid = env->CallIntMethod(
        context->hostBridge,
        context->resolveUidMethod,
        static_cast<jint>(protocol),
        srcArray,
        static_cast<jint>(srcPort),
        dstArray,
        static_cast<jint>(dstPort));

    env->DeleteLocalRef(srcArray);
    env->DeleteLocalRef(dstArray);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return static_cast<std::int32_t>(uid);
}

void onEngineFailure(void* opaque, std::int32_t code) noexcept {
    auto* context = static_cast<JniEngineContext*>(opaque);
    if (context == nullptr || context->hostBridge == nullptr ||
        context->failureMethod == nullptr) {
        return;
    }
    JNIEnv* env = attachOrGetEnv(context->vm);
    if (env == nullptr) return;
    env->CallVoidMethod(context->hostBridge, context->failureMethod, static_cast<jint>(code));
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void destroyEngineContext(JNIEnv* env, JniEngineContext* context) noexcept {
    if (context == nullptr) return;
    if (context->hostBridge != nullptr) env->DeleteGlobalRef(context->hostBridge);
    delete context;
}

jlong nativeStartEngine(JNIEnv* env,
                        jclass,
                        jint sourceFd,
                        jint mode,
                        jint mtu,
                        jbyteArray ipv4Array,
                        jbyteArray ipv6Array,
                        jobject hostBridge) {
    if (sourceFd < 0 || mode < 0 || mode > 1 || mtu < 1280 || mtu > 1500 ||
        ipv4Array == nullptr || ipv6Array == nullptr) {
        return 0;
    }
    if (env->GetArrayLength(ipv4Array) != 4 || env->GetArrayLength(ipv6Array) != 16) {
        return 0;
    }

    std::uint8_t ipv4[4]{};
    std::uint8_t ipv6[16]{};
    env->GetByteArrayRegion(ipv4Array, 0, 4, reinterpret_cast<jbyte*>(ipv4));
    env->GetByteArrayRegion(ipv6Array, 0, 16, reinterpret_cast<jbyte*>(ipv6));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return 0;
    }

    JniEngineContext* context = nullptr;
    GbProtectSocketCallback protectCb = nullptr;
    GbResolveOwnerUidCallback resolveUidCb = nullptr;
    GbEngineFailureCallback failureCb = nullptr;

    if (hostBridge != nullptr) {
        context = new (std::nothrow) JniEngineContext();
        if (context == nullptr) return 0;
        if (env->GetJavaVM(&context->vm) != JNI_OK) {
            delete context;
            return 0;
        }
        jclass bridgeClass = env->GetObjectClass(hostBridge);
        if (bridgeClass == nullptr) {
            delete context;
            return 0;
        }
        context->protectMethod = env->GetMethodID(bridgeClass, "onNativeProtectSocket", "(I)Z");
        context->resolveUidMethod =
            env->GetMethodID(bridgeClass, "onNativeResolveOwnerUid", "(I[BI[BI)I");
        context->failureMethod = env->GetMethodID(bridgeClass, "onNativeEngineFailure", "(I)V");
        env->DeleteLocalRef(bridgeClass);
        if (context->protectMethod == nullptr || context->resolveUidMethod == nullptr ||
            context->failureMethod == nullptr || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            delete context;
            return 0;
        }
        context->hostBridge = env->NewGlobalRef(hostBridge);
        if (context->hostBridge == nullptr) {
            destroyEngineContext(env, context);
            return 0;
        }
        protectCb = onEngineProtectSocket;
        resolveUidCb = onEngineResolveOwnerUid;
        failureCb = onEngineFailure;
    }

    void* rustHandle = gb_vpn_engine_start(
        sourceFd,
        static_cast<std::uint8_t>(mode),
        static_cast<std::uint16_t>(mtu),
        ipv4,
        ipv6,
        context,
        protectCb,
        resolveUidCb,
        failureCb);
    if (rustHandle == nullptr) {
        destroyEngineContext(env, context);
        return 0;
    }

    auto* handle = new (std::nothrow) JniEngineHandle{rustHandle, context};
    if (handle == nullptr) {
        gb_vpn_engine_stop(rustHandle);
        destroyEngineContext(env, context);
        return 0;
    }
    return reinterpret_cast<jlong>(handle);
}

void nativeStopEngine(JNIEnv* env, jclass, jlong opaque) {
    auto* handle = reinterpret_cast<JniEngineHandle*>(opaque);
    if (handle == nullptr) return;
    gb_vpn_engine_stop(handle->rustHandle);
    destroyEngineContext(env, handle->context);
    delete handle;
}

jboolean nativeIsEngineRunning(JNIEnv*, jclass, jlong opaque) {
    auto* handle = reinterpret_cast<const JniEngineHandle*>(opaque);
    if (handle == nullptr) return JNI_FALSE;
    return gb_vpn_engine_is_running(handle->rustHandle) ? JNI_TRUE : JNI_FALSE;
}

jboolean nativeReadEngineMetricsInto(JNIEnv* env, jclass, jlong opaque, jlongArray outMetrics) {
    auto* handle = reinterpret_cast<const JniEngineHandle*>(opaque);
    if (handle == nullptr || outMetrics == nullptr ||
        env->GetArrayLength(outMetrics) < static_cast<jsize>(kEngineMetricsCount)) {
        return JNI_FALSE;
    }
    std::uint64_t values[kEngineMetricsCount]{};
    if (!gb_vpn_engine_read_metrics(handle->rustHandle, values, kEngineMetricsCount)) {
        return JNI_FALSE;
    }
    jlong converted[kEngineMetricsCount]{};
    for (std::size_t i = 0; i < kEngineMetricsCount; ++i) {
        converted[i] = static_cast<jlong>(values[i]);
    }
    env->SetLongArrayRegion(outMetrics, 0, static_cast<jsize>(kEngineMetricsCount), converted);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

jint nativeUpdatePolicies(JNIEnv* env,
                          jclass,
                          jlong opaque,
                          jintArray uidsArray,
                          jbyteArray policiesArray,
                          jintArray ratesArray) {
    auto* handle = reinterpret_cast<const JniEngineHandle*>(opaque);
    if (handle == nullptr || uidsArray == nullptr || policiesArray == nullptr ||
        ratesArray == nullptr) {
        return -1;
    }
    const jsize count = env->GetArrayLength(uidsArray);
    if (count < 0 || env->GetArrayLength(policiesArray) != count ||
        env->GetArrayLength(ratesArray) != count) {
        return -1;
    }
    if (count == 0) {
        return gb_vpn_engine_update_policies(handle->rustHandle, nullptr, nullptr, nullptr, 0);
    }
    const auto n = static_cast<std::size_t>(count);
    std::vector<std::int32_t> uids(n);
    std::vector<std::uint8_t> policies(n);
    std::vector<std::uint32_t> rates(n);
    env->GetIntArrayRegion(uidsArray, 0, count, reinterpret_cast<jint*>(uids.data()));
    env->GetByteArrayRegion(policiesArray, 0, count, reinterpret_cast<jbyte*>(policies.data()));
    env->GetIntArrayRegion(ratesArray, 0, count, reinterpret_cast<jint*>(rates.data()));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return gb_vpn_engine_update_policies(
        handle->rustHandle, uids.data(), policies.data(), rates.data(), n);
}

jint nativeUpdateDnsRules(JNIEnv* env,
                          jclass,
                          jlong opaque,
                          jboolean enabled,
                          jstring joinedDomains) {
    auto* handle = reinterpret_cast<const JniEngineHandle*>(opaque);
    if (handle == nullptr) return -1;
    if (joinedDomains == nullptr) {
        return gb_vpn_engine_update_dns(handle->rustHandle, enabled == JNI_TRUE, nullptr, 0);
    }
    const char* utf = env->GetStringUTFChars(joinedDomains, nullptr);
    if (utf == nullptr) return -1;
    const std::size_t len = std::strlen(utf);
    const std::int32_t stored = gb_vpn_engine_update_dns(
        handle->rustHandle,
        enabled == JNI_TRUE,
        reinterpret_cast<const std::uint8_t*>(utf),
        len);
    env->ReleaseStringUTFChars(joinedDomains, utf);
    return stored;
}

jboolean nativeUpdateUnderlay(JNIEnv*,
                              jclass,
                              jlong opaque,
                              jboolean hasNetwork,
                              jlong networkHandle,
                              jint observedMtu,
                              jboolean validated,
                              jboolean dscpOptIn) {
    auto* handle = reinterpret_cast<const JniEngineHandle*>(opaque);
    if (handle == nullptr) return JNI_FALSE;
    const bool updated = gb_vpn_engine_update_underlay(
        handle->rustHandle,
        hasNetwork == JNI_TRUE,
        static_cast<std::uint64_t>(networkHandle),
        static_cast<std::int32_t>(observedMtu),
        validated == JNI_TRUE,
        dscpOptIn == JNI_TRUE);
    return updated ? JNI_TRUE : JNI_FALSE;
}

JNINativeMethod methods[] = {
    {const_cast<char*>("nativeStartEngine"), const_cast<char*>("(III[B[BLcom/thapp/gamebooster/engines/vpn/relay/NativeVpnHostBridge;)J"), reinterpret_cast<void*>(nativeStartEngine)},
    {const_cast<char*>("nativeStopEngine"), const_cast<char*>("(J)V"), reinterpret_cast<void*>(nativeStopEngine)},
    {const_cast<char*>("nativeIsEngineRunning"), const_cast<char*>("(J)Z"), reinterpret_cast<void*>(nativeIsEngineRunning)},
    {const_cast<char*>("nativeReadEngineMetricsInto"), const_cast<char*>("(J[J)Z"), reinterpret_cast<void*>(nativeReadEngineMetricsInto)},
    {const_cast<char*>("nativeUpdatePolicies"), const_cast<char*>("(J[I[B[I)I"), reinterpret_cast<void*>(nativeUpdatePolicies)},
    {const_cast<char*>("nativeUpdateDnsRules"), const_cast<char*>("(JZLjava/lang/String;)I"), reinterpret_cast<void*>(nativeUpdateDnsRules)},
    {const_cast<char*>("nativeUpdateUnderlay"), const_cast<char*>("(JZJIZZ)Z"), reinterpret_cast<void*>(nativeUpdateUnderlay)},
};

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass nativeClass = env->FindClass(
        "com/thapp/gamebooster/engines/vpn/relay/NativeVpnCore");
    if (nativeClass == nullptr) return JNI_ERR;
    const jint registered = env->RegisterNatives(
        nativeClass, methods, static_cast<jint>(sizeof(methods) / sizeof(methods[0])));
    env->DeleteLocalRef(nativeClass);
    if (registered != JNI_OK) {
        return JNI_ERR;
    }
    if (!gb::jni::registerAdbCoreNatives(env)) {
        return JNI_ERR;
    }
    if (!gb::jni::registerIpcCodecNatives(env)) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
