#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <climits>
#include <new>
#include <utility>
#include <vector>

extern "C" {
std::size_t gb_vpn_refusal(const std::uint8_t*, std::size_t,
                           std::uint8_t*, std::size_t) noexcept;
bool gb_qos_configure(std::int32_t, std::int32_t) noexcept;
void gb_qos_remove(std::int32_t) noexcept;
void gb_qos_clear() noexcept;
bool gb_qos_has_limit(std::int32_t) noexcept;
std::int32_t gb_qos_available(std::int32_t, std::int32_t) noexcept;
std::int32_t gb_qos_reserve(std::int32_t, std::int32_t, std::int32_t) noexcept;
bool gb_qos_reserve_datagram(std::int32_t, std::int32_t, std::int32_t) noexcept;
bool gb_qos_settle(std::int32_t, std::int32_t, std::int32_t, std::int32_t) noexcept;
bool gb_qos_commit_datagram(std::int32_t, std::int32_t, std::int32_t) noexcept;
void gb_qos_refund_datagram(std::int32_t, std::int32_t, std::int32_t) noexcept;
std::int32_t gb_qos_suggested_window(std::int32_t, std::int32_t) noexcept;
bool gb_qos_stats(std::uint64_t*, std::size_t) noexcept;

using GbTunReadyCallback = bool (*)(void*);
using GbTunPacketCallback = bool (*)(void*, std::size_t);
using GbTunFailureCallback = void (*)(void*, std::int32_t);
using GbTunFinishCallback = void (*)(void*);
void* gb_tun_start(std::int32_t, std::uint32_t, std::uint8_t*, std::size_t,
                   void*, GbTunReadyCallback, GbTunPacketCallback,
                   GbTunFailureCallback, GbTunFinishCallback) noexcept;
void gb_tun_stop(void*) noexcept;
}

namespace {

struct JniTunContext {
    JavaVM* vm{};
    jobject callbacks{};
    jobject packetBuffer{};
    jmethodID readyMethod{};
    jmethodID packetMethod{};
    jmethodID failureMethod{};
    std::vector<std::uint8_t> packetStorage;
};

struct JniTunHandle {
    void* rustHandle{};
    JniTunContext* context{};
};

struct ThreadJniEnvironment {
    JavaVM* vm{};
    JNIEnv* env{};
    bool attachedByReader{};
};

thread_local ThreadJniEnvironment readerEnvironment;

JNIEnv* environmentFor(JniTunContext& context) noexcept {
    if (readerEnvironment.vm == context.vm && readerEnvironment.env != nullptr) {
        return readerEnvironment.env;
    }

    JNIEnv* env = nullptr;
    const jint state = context.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (state == JNI_OK) {
        readerEnvironment = ThreadJniEnvironment{context.vm, env, false};
        return env;
    }
    if (state != JNI_EDETACHED ||
        context.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK) {
        return nullptr;
    }
    readerEnvironment = ThreadJniEnvironment{context.vm, env, true};
    return env;
}

void finishReaderEnvironment(JniTunContext& context) noexcept {
    if (readerEnvironment.vm == context.vm && readerEnvironment.attachedByReader) {
        static_cast<void>(context.vm->DetachCurrentThread());
    }
    readerEnvironment = ThreadJniEnvironment{};
}

bool onTunReady(void* opaque) noexcept {
    auto* context = static_cast<JniTunContext*>(opaque);
    if (context == nullptr) return false;
    JNIEnv* env = environmentFor(*context);
    if (env == nullptr) return false;
    const jboolean ready = env->CallBooleanMethod(context->callbacks, context->readyMethod);
    const bool exceptional = env->ExceptionCheck();
    if (exceptional) env->ExceptionClear();
    return !exceptional && ready == JNI_TRUE;
}

bool onTunPacket(void* opaque, std::size_t length) noexcept {
    auto* context = static_cast<JniTunContext*>(opaque);
    if (context == nullptr || length > context->packetStorage.size()) return false;
    JNIEnv* env = environmentFor(*context);
    if (env == nullptr) return false;
    const jboolean accepted = env->CallBooleanMethod(
        context->callbacks, context->packetMethod,
        context->packetBuffer, static_cast<jint>(length));
    const bool exceptional = env->ExceptionCheck();
    if (exceptional) env->ExceptionClear();
    return !exceptional && accepted == JNI_TRUE;
}

void onTunFailure(void* opaque, std::int32_t code) noexcept {
    auto* context = static_cast<JniTunContext*>(opaque);
    if (context == nullptr) return;
    JNIEnv* env = environmentFor(*context);
    if (env == nullptr) return;
    env->CallVoidMethod(context->callbacks, context->failureMethod,
                        static_cast<jint>(code));
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void onTunFinished(void* opaque) noexcept {
    auto* context = static_cast<JniTunContext*>(opaque);
    if (context == nullptr) return;
    finishReaderEnvironment(*context);
}

void destroyContext(JNIEnv* env, JniTunContext* context) noexcept {
    if (context == nullptr) return;
    if (context->callbacks != nullptr) env->DeleteGlobalRef(context->callbacks);
    if (context->packetBuffer != nullptr) env->DeleteGlobalRef(context->packetBuffer);
    delete context;
}

jint nativeRefusal(JNIEnv* env, jclass, jobject input, jint length, jobject output) {
    if (input == nullptr || output == nullptr || length <= 0) return 0;
    auto* inputData = static_cast<const std::uint8_t*>(env->GetDirectBufferAddress(input));
    auto* outputData = static_cast<std::uint8_t*>(env->GetDirectBufferAddress(output));
    const jlong inputCapacity = env->GetDirectBufferCapacity(input);
    const jlong outputCapacity = env->GetDirectBufferCapacity(output);
    if (inputData == nullptr || outputData == nullptr || inputCapacity < length ||
        outputCapacity <= 0) return 0;
    const auto result = gb_vpn_refusal(
        inputData, static_cast<std::size_t>(length), outputData,
        static_cast<std::size_t>(outputCapacity));
    if (result > static_cast<std::size_t>(INT32_MAX)) return 0;
    return static_cast<jint>(result);
}

jlong nativeStartTun(JNIEnv* env, jclass, jint sourceFd, jint mtu, jobject callbacks) {
    if (sourceFd < 0 || mtu < 1280 || mtu > 1500 || callbacks == nullptr) return 0;
    auto context = new (std::nothrow) JniTunContext();
    if (context == nullptr) return 0;
    if (env->GetJavaVM(&context->vm) != JNI_OK) {
        delete context;
        return 0;
    }

    jclass callbackClass = env->GetObjectClass(callbacks);
    if (callbackClass == nullptr) {
        delete context;
        return 0;
    }
    context->readyMethod = env->GetMethodID(callbackClass, "onNativeTunReady", "()Z");
    context->packetMethod = env->GetMethodID(
        callbackClass, "onNativeTunPacket", "(Ljava/nio/ByteBuffer;I)Z");
    context->failureMethod = env->GetMethodID(callbackClass, "onNativeTunFailure", "(I)V");
    env->DeleteLocalRef(callbackClass);
    if (context->readyMethod == nullptr || context->packetMethod == nullptr ||
        context->failureMethod == nullptr || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        delete context;
        return 0;
    }

    context->callbacks = env->NewGlobalRef(callbacks);
    try {
        context->packetStorage.resize(static_cast<std::size_t>(mtu) + 1);
    } catch (...) {
        destroyContext(env, context);
        return 0;
    }
    jobject localBuffer = env->NewDirectByteBuffer(
        context->packetStorage.data(), static_cast<jlong>(context->packetStorage.size()));
    if (context->callbacks == nullptr || localBuffer == nullptr) {
        if (localBuffer != nullptr) env->DeleteLocalRef(localBuffer);
        destroyContext(env, context);
        return 0;
    }
    context->packetBuffer = env->NewGlobalRef(localBuffer);
    env->DeleteLocalRef(localBuffer);
    if (context->packetBuffer == nullptr) {
        destroyContext(env, context);
        return 0;
    }

    void* rustHandle = gb_tun_start(
        sourceFd, static_cast<std::uint32_t>(mtu),
        context->packetStorage.data(), context->packetStorage.size(),
        context, onTunReady, onTunPacket, onTunFailure, onTunFinished);
    if (rustHandle == nullptr) {
        destroyContext(env, context);
        return 0;
    }

    auto* handle = new (std::nothrow) JniTunHandle{rustHandle, context};
    if (handle == nullptr) {
        gb_tun_stop(rustHandle);
        destroyContext(env, context);
        return 0;
    }
    return reinterpret_cast<jlong>(handle);
}

void nativeStopTun(JNIEnv* env, jclass, jlong opaque) {
    auto* handle = reinterpret_cast<JniTunHandle*>(opaque);
    if (handle == nullptr) return;
    gb_tun_stop(handle->rustHandle);
    destroyContext(env, handle->context);
    delete handle;
}

jboolean nativeQosConfigure(JNIEnv*, jclass, jint uid, jint rate) {
    return gb_qos_configure(uid, rate) ? JNI_TRUE : JNI_FALSE;
}
void nativeQosRemove(JNIEnv*, jclass, jint uid) { gb_qos_remove(uid); }
void nativeQosClear(JNIEnv*, jclass) { gb_qos_clear(); }
jboolean nativeQosHasLimit(JNIEnv*, jclass, jint uid) {
    return gb_qos_has_limit(uid) ? JNI_TRUE : JNI_FALSE;
}
jint nativeQosAvailable(JNIEnv*, jclass, jint uid, jint direction) {
    return gb_qos_available(uid, direction);
}
jint nativeQosReserve(JNIEnv*, jclass, jint uid, jint direction, jint wanted) {
    return gb_qos_reserve(uid, direction, wanted);
}
jboolean nativeQosReserveDatagram(JNIEnv*, jclass, jint uid, jint direction, jint length) {
    return gb_qos_reserve_datagram(uid, direction, length) ? JNI_TRUE : JNI_FALSE;
}
jboolean nativeQosSettle(JNIEnv*, jclass, jint uid, jint direction,
                         jint reserved, jint actual) {
    return gb_qos_settle(uid, direction, reserved, actual) ? JNI_TRUE : JNI_FALSE;
}
jboolean nativeQosCommitDatagram(JNIEnv*, jclass, jint uid, jint direction, jint bytes) {
    return gb_qos_commit_datagram(uid, direction, bytes) ? JNI_TRUE : JNI_FALSE;
}
void nativeQosRefundDatagram(JNIEnv*, jclass, jint uid, jint direction, jint bytes) {
    gb_qos_refund_datagram(uid, direction, bytes);
}
jint nativeQosSuggestedWindow(JNIEnv*, jclass, jint uid, jint maximum) {
    return gb_qos_suggested_window(uid, maximum);
}
jlongArray nativeQosStats(JNIEnv* env, jclass) {
    std::uint64_t values[4]{};
    if (!gb_qos_stats(values, 4)) return nullptr;
    jlong converted[4] = {
        static_cast<jlong>(values[0]), static_cast<jlong>(values[1]),
        static_cast<jlong>(values[2]), static_cast<jlong>(values[3])};
    jlongArray result = env->NewLongArray(4);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, 4, converted);
    return result;
}

JNINativeMethod methods[] = {
    {const_cast<char*>("nativeRefusal"), const_cast<char*>("(Ljava/nio/ByteBuffer;ILjava/nio/ByteBuffer;)I"), reinterpret_cast<void*>(nativeRefusal)},
    {const_cast<char*>("nativeStartTun"), const_cast<char*>("(IILcom/thapp/gamebooster/engines/vpn/relay/NativeTunCallbacks;)J"), reinterpret_cast<void*>(nativeStartTun)},
    {const_cast<char*>("nativeStopTun"), const_cast<char*>("(J)V"), reinterpret_cast<void*>(nativeStopTun)},
    {const_cast<char*>("nativeQosConfigure"), const_cast<char*>("(II)Z"), reinterpret_cast<void*>(nativeQosConfigure)},
    {const_cast<char*>("nativeQosRemove"), const_cast<char*>("(I)V"), reinterpret_cast<void*>(nativeQosRemove)},
    {const_cast<char*>("nativeQosClear"), const_cast<char*>("()V"), reinterpret_cast<void*>(nativeQosClear)},
    {const_cast<char*>("nativeQosHasLimit"), const_cast<char*>("(I)Z"), reinterpret_cast<void*>(nativeQosHasLimit)},
    {const_cast<char*>("nativeQosAvailable"), const_cast<char*>("(II)I"), reinterpret_cast<void*>(nativeQosAvailable)},
    {const_cast<char*>("nativeQosReserve"), const_cast<char*>("(III)I"), reinterpret_cast<void*>(nativeQosReserve)},
    {const_cast<char*>("nativeQosReserveDatagram"), const_cast<char*>("(III)Z"), reinterpret_cast<void*>(nativeQosReserveDatagram)},
    {const_cast<char*>("nativeQosSettle"), const_cast<char*>("(IIII)Z"), reinterpret_cast<void*>(nativeQosSettle)},
    {const_cast<char*>("nativeQosCommitDatagram"), const_cast<char*>("(III)Z"), reinterpret_cast<void*>(nativeQosCommitDatagram)},
    {const_cast<char*>("nativeQosRefundDatagram"), const_cast<char*>("(III)V"), reinterpret_cast<void*>(nativeQosRefundDatagram)},
    {const_cast<char*>("nativeQosSuggestedWindow"), const_cast<char*>("(II)I"), reinterpret_cast<void*>(nativeQosSuggestedWindow)},
    {const_cast<char*>("nativeQosStats"), const_cast<char*>("()[J"), reinterpret_cast<void*>(nativeQosStats)},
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
    return registered == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
