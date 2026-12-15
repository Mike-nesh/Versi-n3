#include "jni/ipc_codec_jni.hpp"

#include <cstddef>
#include <cstdint>

extern "C" {

std::int32_t gb_ipc_legacy_control(std::uint32_t client_uid,
                                   std::uint8_t operation,
                                   std::uint64_t timeout_ms,
                                   std::uint8_t* out_status,
                                   std::uint8_t* out_msg_buf,
                                   std::size_t out_msg_cap,
                                   std::size_t* out_msg_len) noexcept;

std::int32_t gb_ipc_probe_daemon(std::uint32_t client_uid,
                                 std::uint8_t* out_owner,
                                 std::uint8_t* out_msg_buf,
                                 std::size_t out_msg_cap,
                                 std::size_t* out_msg_len) noexcept;

std::int32_t gb_ipc_read_diagnostics(std::uint32_t client_uid,
                                     std::uint16_t subsystem_id,
                                     std::uint32_t sequence,
                                     std::uint64_t timeout_ms,
                                     std::uint64_t* out_fields,
                                     std::size_t out_fields_cap) noexcept;

std::int32_t gb_ipc_read_all_diagnostics(std::uint32_t client_uid,
                                         std::uint32_t start_sequence,
                                         std::uint64_t timeout_ms,
                                         std::uint64_t* out_fields,
                                         std::size_t out_fields_cap,
                                         std::size_t* out_count) noexcept;

std::int32_t gb_ipc_send_command(std::uint32_t client_uid,
                                 std::uint16_t subsystem_id,
                                 std::uint16_t opcode,
                                 const std::uint8_t* payload_ptr,
                                 std::size_t payload_len,
                                 std::uint32_t sequence,
                                 std::uint64_t timeout_ms,
                                 std::uint8_t* out_status,
                                 std::uint8_t* out_body_buf,
                                 std::size_t out_body_cap,
                                 std::size_t* out_body_len) noexcept;

std::int32_t gb_ipc_update_session(std::uint32_t client_uid,
                                   bool active,
                                   std::int32_t pid,
                                   std::uint8_t profile,
                                   const std::uint8_t* pkg_ptr,
                                   std::size_t pkg_len,
                                   std::uint32_t sequence,
                                   std::uint64_t timeout_ms,
                                   std::uint8_t* out_status) noexcept;

std::int32_t gb_codec_profile_seal_base64(const std::uint8_t* raw_body_ptr,
                                          std::size_t raw_body_len,
                                          std::uint8_t* out_buf,
                                          std::size_t out_cap,
                                          std::size_t* out_len) noexcept;

std::int32_t gb_codec_profile_open_base64(const std::uint8_t* encoded_ptr,
                                          std::size_t encoded_len,
                                          std::uint8_t* out_buf,
                                          std::size_t out_cap,
                                          std::size_t* out_len) noexcept;

std::int32_t gb_codec_profile_snapshot_seal(const std::uint8_t* raw_body_ptr,
                                            std::size_t raw_body_len,
                                            std::uint8_t* out_buf,
                                            std::size_t out_cap,
                                            std::size_t* out_len) noexcept;

std::int32_t gb_codec_profile_snapshot_open(const std::uint8_t* sealed_ptr,
                                            std::size_t sealed_len,
                                            std::uint8_t* out_buf,
                                            std::size_t out_cap,
                                            std::size_t* out_len) noexcept;

std::int32_t gb_codec_tuning_journal_seal(const std::uint8_t* raw_body_ptr,
                                          std::size_t raw_body_len,
                                          std::uint8_t* out_buf,
                                          std::size_t out_cap,
                                          std::size_t* out_len) noexcept;

std::int32_t gb_codec_tuning_journal_open(const std::uint8_t* sealed_ptr,
                                          std::size_t sealed_len,
                                          std::uint8_t* out_buf,
                                          std::size_t out_cap,
                                          std::size_t* out_len) noexcept;

std::int32_t gb_codec_extended_journal_seal_base64(const std::uint8_t* raw_body_ptr,
                                                   std::size_t raw_body_len,
                                                   std::uint8_t* out_buf,
                                                   std::size_t out_cap,
                                                   std::size_t* out_len) noexcept;

std::int32_t gb_codec_extended_journal_open_base64(const std::uint8_t* encoded_ptr,
                                                   std::size_t encoded_len,
                                                   std::uint8_t* out_buf,
                                                   std::size_t out_cap,
                                                   std::size_t* out_len) noexcept;

std::int32_t gb_codec_validate_tuning_transaction(const std::uint8_t* existing_keys_ptr,
                                                  std::size_t existing_keys_len,
                                                  const std::uint8_t* new_keys_ptr,
                                                  std::size_t new_keys_len) noexcept;
}

namespace {

constexpr std::int32_t kErrInvalidInput = -1;
constexpr std::int32_t kErrBufferTooSmall = -8;
constexpr std::size_t kDiagFieldsPerSubsystem = 6;
constexpr std::size_t kAllSubsystemsCount = 17;
constexpr std::size_t kAllDiagFields = kDiagFieldsPerSubsystem * kAllSubsystemsCount;

void writeOutInt(JNIEnv* env, jintArray target, jsize index, jint value) noexcept {
    if (target == nullptr || env->GetArrayLength(target) <= index) return;
    env->SetIntArrayRegion(target, index, 1, &value);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

bool directBufferSpan(JNIEnv* env,
                      jobject buffer,
                      std::uint8_t*& outPtr,
                      std::size_t& outCap) noexcept {
    outPtr = nullptr;
    outCap = 0;
    if (buffer == nullptr) return false;
    void* addr = env->GetDirectBufferAddress(buffer);
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    if (addr == nullptr || cap < 0) return false;
    outPtr = static_cast<std::uint8_t*>(addr);
    outCap = static_cast<std::size_t>(cap);
    return true;
}

jint nativeLegacyControl(JNIEnv* env,
                         jclass,
                         jint clientUid,
                         jint operation,
                         jlong timeoutMs,
                         jintArray outStatus,
                         jobject outMsgBuf,
                         jintArray outMsgLen) {
    if (clientUid < 10000 || operation < 1 || operation > 3 || timeoutMs <= 0) {
        return kErrInvalidInput;
    }
    std::uint8_t* msgPtr = nullptr;
    std::size_t msgCap = 0;
    if (!directBufferSpan(env, outMsgBuf, msgPtr, msgCap)) {
        return kErrInvalidInput;
    }
    std::uint8_t status = 0;
    std::size_t msgLen = 0;
    const std::int32_t rc = gb_ipc_legacy_control(
        static_cast<std::uint32_t>(clientUid),
        static_cast<std::uint8_t>(operation),
        static_cast<std::uint64_t>(timeoutMs),
        &status,
        msgPtr,
        msgCap,
        &msgLen);
    writeOutInt(env, outStatus, 0, static_cast<jint>(status));
    writeOutInt(env, outMsgLen, 0, static_cast<jint>(msgLen));
    return static_cast<jint>(rc);
}

jint nativeProbeDaemon(JNIEnv* env,
                       jclass,
                       jint clientUid,
                       jintArray outOwner,
                       jobject outMsgBuf,
                       jintArray outMsgLen) {
    if (clientUid < 10000) {
        return kErrInvalidInput;
    }
    std::uint8_t* msgPtr = nullptr;
    std::size_t msgCap = 0;
    if (!directBufferSpan(env, outMsgBuf, msgPtr, msgCap)) {
        return kErrInvalidInput;
    }
    std::uint8_t owner = 4;
    std::size_t msgLen = 0;
    const std::int32_t rc = gb_ipc_probe_daemon(
        static_cast<std::uint32_t>(clientUid),
        &owner,
        msgPtr,
        msgCap,
        &msgLen);
    writeOutInt(env, outOwner, 0, static_cast<jint>(owner));
    writeOutInt(env, outMsgLen, 0, static_cast<jint>(msgLen));
    return static_cast<jint>(rc);
}

jint nativeReadDiagnostics(JNIEnv* env,
                           jclass,
                           jint clientUid,
                           jint subsystemId,
                           jint sequence,
                           jlong timeoutMs,
                           jlongArray outFields) {
    if (clientUid < 10000 || subsystemId < 1 || subsystemId > 17 ||
        sequence == 0 || timeoutMs <= 0 || outFields == nullptr) {
        return kErrInvalidInput;
    }
    if (env->GetArrayLength(outFields) < static_cast<jsize>(kDiagFieldsPerSubsystem)) {
        return kErrBufferTooSmall;
    }
    std::uint64_t raw[kDiagFieldsPerSubsystem]{};
    const std::int32_t rc = gb_ipc_read_diagnostics(
        static_cast<std::uint32_t>(clientUid),
        static_cast<std::uint16_t>(subsystemId),
        static_cast<std::uint32_t>(sequence),
        static_cast<std::uint64_t>(timeoutMs),
        raw,
        kDiagFieldsPerSubsystem);
    if (rc == 0) {
        jlong converted[kDiagFieldsPerSubsystem]{};
        for (std::size_t i = 0; i < kDiagFieldsPerSubsystem; ++i) {
            converted[i] = static_cast<jlong>(raw[i]);
        }
        env->SetLongArrayRegion(
            outFields, 0, static_cast<jsize>(kDiagFieldsPerSubsystem), converted);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return kErrInvalidInput;
        }
    }
    return static_cast<jint>(rc);
}

jint nativeReadAllDiagnostics(JNIEnv* env,
                              jclass,
                              jint clientUid,
                              jint startSequence,
                              jlong timeoutMs,
                              jlongArray outFields,
                              jintArray outCount) {
    if (clientUid < 10000 || startSequence == 0 || timeoutMs <= 0 || outFields == nullptr) {
        return kErrInvalidInput;
    }
    if (env->GetArrayLength(outFields) < static_cast<jsize>(kAllDiagFields)) {
        return kErrBufferTooSmall;
    }
    std::uint64_t raw[kAllDiagFields]{};
    std::size_t count = 0;
    const std::int32_t rc = gb_ipc_read_all_diagnostics(
        static_cast<std::uint32_t>(clientUid),
        static_cast<std::uint32_t>(startSequence),
        static_cast<std::uint64_t>(timeoutMs),
        raw,
        kAllDiagFields,
        &count);
    writeOutInt(env, outCount, 0, static_cast<jint>(count));
    if (count > 0) {
        const std::size_t elems = count * kDiagFieldsPerSubsystem;
        jlong converted[kAllDiagFields]{};
        for (std::size_t i = 0; i < elems; ++i) {
            converted[i] = static_cast<jlong>(raw[i]);
        }
        env->SetLongArrayRegion(outFields, 0, static_cast<jsize>(elems), converted);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return kErrInvalidInput;
        }
    }
    return static_cast<jint>(rc);
}

jint nativeSendCommand(JNIEnv* env,
                       jclass,
                       jint clientUid,
                       jint subsystemId,
                       jint opcode,
                       jbyteArray payloadArray,
                       jint payloadLen,
                       jint sequence,
                       jlong timeoutMs,
                       jintArray outStatus,
                       jobject outBodyBuf,
                       jintArray outBodyLen) {
    if (clientUid < 10000 || subsystemId < 0 || subsystemId > 65535 ||
        opcode < 1 || opcode > 65535 || payloadLen < 0 ||
        sequence == 0 || timeoutMs <= 0) {
        return kErrInvalidInput;
    }
    std::uint8_t* bodyPtr = nullptr;
    std::size_t bodyCap = 0;
    if (!directBufferSpan(env, outBodyBuf, bodyPtr, bodyCap)) {
        return kErrInvalidInput;
    }

    std::uint8_t stackPayload[512]{};
    const std::uint8_t* payloadPtr = nullptr;
    const auto len = static_cast<std::size_t>(payloadLen);
    if (len > 0) {
        if (payloadArray == nullptr || len > sizeof(stackPayload) ||
            env->GetArrayLength(payloadArray) < payloadLen) {
            return kErrInvalidInput;
        }
        env->GetByteArrayRegion(
            payloadArray, 0, payloadLen, reinterpret_cast<jbyte*>(stackPayload));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return kErrInvalidInput;
        }
        payloadPtr = stackPayload;
    }

    std::uint8_t status = 0;
    std::size_t bodyLen = 0;
    const std::int32_t rc = gb_ipc_send_command(
        static_cast<std::uint32_t>(clientUid),
        static_cast<std::uint16_t>(subsystemId),
        static_cast<std::uint16_t>(opcode),
        payloadPtr,
        len,
        static_cast<std::uint32_t>(sequence),
        static_cast<std::uint64_t>(timeoutMs),
        &status,
        bodyPtr,
        bodyCap,
        &bodyLen);
    writeOutInt(env, outStatus, 0, static_cast<jint>(status));
    writeOutInt(env, outBodyLen, 0, static_cast<jint>(bodyLen));
    return static_cast<jint>(rc);
}

jint nativeUpdateSession(JNIEnv* env,
                         jclass,
                         jint clientUid,
                         jboolean active,
                         jint pid,
                         jint profile,
                         jbyteArray pkgArray,
                         jint sequence,
                         jlong timeoutMs,
                         jintArray outStatus) {
    if (clientUid < 10000 || profile < 0 || profile > 255 ||
        sequence == 0 || timeoutMs <= 0) {
        return kErrInvalidInput;
    }
    std::uint8_t stackPkg[256]{};
    const std::uint8_t* pkgPtr = nullptr;
    std::size_t pkgLen = 0;
    if (pkgArray != nullptr) {
        const jsize arrLen = env->GetArrayLength(pkgArray);
        if (arrLen < 0 || static_cast<std::size_t>(arrLen) > sizeof(stackPkg)) {
            return kErrInvalidInput;
        }
        if (arrLen > 0) {
            env->GetByteArrayRegion(
                pkgArray, 0, arrLen, reinterpret_cast<jbyte*>(stackPkg));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return kErrInvalidInput;
            }
            pkgPtr = stackPkg;
            pkgLen = static_cast<std::size_t>(arrLen);
        }
    }

    std::uint8_t status = 0;
    const std::int32_t rc = gb_ipc_update_session(
        static_cast<std::uint32_t>(clientUid),
        active == JNI_TRUE,
        static_cast<std::int32_t>(pid),
        static_cast<std::uint8_t>(profile),
        pkgPtr,
        pkgLen,
        static_cast<std::uint32_t>(sequence),
        static_cast<std::uint64_t>(timeoutMs),
        &status);
    writeOutInt(env, outStatus, 0, static_cast<jint>(status));
    return static_cast<jint>(rc);
}

jint nativeCodecTransform(JNIEnv* env,
                          jclass,
                          jint op,
                          jobject inputBuf,
                          jint inputLen,
                          jobject outBuf,
                          jintArray outLen) {
    if (inputLen < 0) return kErrInvalidInput;
    std::uint8_t* inPtr = nullptr;
    std::size_t inCap = 0;
    std::uint8_t* outPtr = nullptr;
    std::size_t outCap = 0;
    if (!directBufferSpan(env, inputBuf, inPtr, inCap) ||
        !directBufferSpan(env, outBuf, outPtr, outCap)) {
        return kErrInvalidInput;
    }
    const auto inLen = static_cast<std::size_t>(inputLen);
    if (inLen > inCap) return kErrInvalidInput;

    std::size_t written = 0;
    std::int32_t rc = kErrInvalidInput;
    switch (op) {
        case 1:
            rc = gb_codec_profile_seal_base64(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 2:
            rc = gb_codec_profile_open_base64(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 3:
            rc = gb_codec_profile_snapshot_seal(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 4:
            rc = gb_codec_profile_snapshot_open(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 5:
            rc = gb_codec_tuning_journal_seal(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 6:
            rc = gb_codec_tuning_journal_open(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 7:
            rc = gb_codec_extended_journal_seal_base64(inPtr, inLen, outPtr, outCap, &written);
            break;
        case 8:
            rc = gb_codec_extended_journal_open_base64(inPtr, inLen, outPtr, outCap, &written);
            break;
        default:
            return kErrInvalidInput;
    }
    writeOutInt(env, outLen, 0, static_cast<jint>(written));
    return static_cast<jint>(rc);
}

jint nativeValidateTuningTransaction(JNIEnv* env,
                                     jclass,
                                     jobject existingKeysBuf,
                                     jint existingKeysLen,
                                     jobject newKeysBuf,
                                     jint newKeysLen) {
    if (existingKeysLen < 0 || newKeysLen < 0) return kErrInvalidInput;
    std::uint8_t* existingPtr = nullptr;
    std::size_t existingCap = 0;
    std::uint8_t* newPtr = nullptr;
    std::size_t newCap = 0;
    if (!directBufferSpan(env, existingKeysBuf, existingPtr, existingCap) ||
        !directBufferSpan(env, newKeysBuf, newPtr, newCap)) {
        return kErrInvalidInput;
    }
    if (static_cast<std::size_t>(existingKeysLen) > existingCap ||
        static_cast<std::size_t>(newKeysLen) > newCap) {
        return kErrInvalidInput;
    }
    return static_cast<jint>(gb_codec_validate_tuning_transaction(
        existingPtr,
        static_cast<std::size_t>(existingKeysLen),
        newPtr,
        static_cast<std::size_t>(newKeysLen)));
}

JNINativeMethod kIpcCodecMethods[] = {
    {const_cast<char*>("nativeLegacyControl"),
     const_cast<char*>("(IIJ[ILjava/nio/ByteBuffer;[I)I"),
     reinterpret_cast<void*>(nativeLegacyControl)},
    {const_cast<char*>("nativeProbeDaemon"),
     const_cast<char*>("(I[ILjava/nio/ByteBuffer;[I)I"),
     reinterpret_cast<void*>(nativeProbeDaemon)},
    {const_cast<char*>("nativeReadDiagnostics"),
     const_cast<char*>("(IIIJ[J)I"),
     reinterpret_cast<void*>(nativeReadDiagnostics)},
    {const_cast<char*>("nativeReadAllDiagnostics"),
     const_cast<char*>("(IIJ[J[I)I"),
     reinterpret_cast<void*>(nativeReadAllDiagnostics)},
    {const_cast<char*>("nativeSendCommand"),
     const_cast<char*>("(III[BIIJ[ILjava/nio/ByteBuffer;[I)I"),
     reinterpret_cast<void*>(nativeSendCommand)},
    {const_cast<char*>("nativeUpdateSession"),
     const_cast<char*>("(IZII[BIJ[I)I"),
     reinterpret_cast<void*>(nativeUpdateSession)},
    {const_cast<char*>("nativeCodecTransform"),
     const_cast<char*>("(ILjava/nio/ByteBuffer;ILjava/nio/ByteBuffer;[I)I"),
     reinterpret_cast<void*>(nativeCodecTransform)},
    {const_cast<char*>("nativeValidateTuningTransaction"),
     const_cast<char*>("(Ljava/nio/ByteBuffer;ILjava/nio/ByteBuffer;I)I"),
     reinterpret_cast<void*>(nativeValidateTuningTransaction)},
};

}  // namespace

namespace gb::jni {

bool registerIpcCodecNatives(JNIEnv* env) noexcept {
    if (env == nullptr) return false;
    jclass nativeClass = env->FindClass(
        "com/thapp/gamebooster/infrastructure/ipc/NativeIpcBridge");
    if (nativeClass == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    const jint registered = env->RegisterNatives(
        nativeClass,
        kIpcCodecMethods,
        static_cast<jint>(sizeof(kIpcCodecMethods) / sizeof(kIpcCodecMethods[0])));
    env->DeleteLocalRef(nativeClass);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return registered == JNI_OK;
}

}  // namespace gb::jni
