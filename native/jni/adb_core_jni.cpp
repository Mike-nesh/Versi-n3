#include "jni/adb_core_jni.hpp"

#include <cstddef>
#include <cstdint>
#include <vector>

extern "C" {

struct GbAdbBytes {
    std::uint8_t* ptr;
    std::size_t len;
};

struct GbAdbShellOutput {
    std::int32_t exit_code;
    std::uint8_t* stdout_ptr;
    std::size_t stdout_len;
    std::uint8_t* stderr_ptr;
    std::size_t stderr_len;
};

void gb_adb_bytes_free(std::uint8_t* ptr, std::size_t len) noexcept;

void* gb_adb_engine_open(const std::uint8_t* vault_path_ptr,
                         std::size_t vault_path_len,
                         const std::uint8_t* kek_ptr,
                         std::size_t kek_len,
                         std::int32_t* out_err) noexcept;

void gb_adb_engine_destroy(void* handle) noexcept;
bool gb_adb_has_saved_pairing(const void* handle) noexcept;
bool gb_adb_can_auto_reconnect(const void* handle,
                               std::int64_t now_wall_ms,
                               std::int32_t boot_count) noexcept;
std::int32_t gb_adb_connection_blocker(const void* handle,
                                       std::int64_t now_wall_ms,
                                       std::int32_t boot_count) noexcept;
std::int32_t gb_adb_last_verified_port(const void* handle) noexcept;
bool gb_adb_is_connected(const void* handle) noexcept;
std::int32_t gb_adb_active_port(const void* handle) noexcept;
std::int64_t gb_adb_active_generation(const void* handle) noexcept;
bool gb_adb_active_is_tls(const void* handle) noexcept;

std::int32_t gb_adb_pair(const void* handle,
                         std::uint16_t port,
                         const std::uint8_t* code_ptr,
                         std::size_t code_len,
                         std::int64_t now_wall_ms,
                         std::int32_t boot_count,
                         GbAdbBytes* out_guid) noexcept;

std::int32_t gb_adb_connect_tls(const void* handle,
                                std::uint16_t port,
                                std::int64_t now_wall_ms,
                                std::int32_t boot_count,
                                std::uint64_t* out_generation) noexcept;

std::int32_t gb_adb_connect_legacy(const void* handle,
                                   std::uint16_t port,
                                   std::uint64_t* out_generation) noexcept;

std::int32_t gb_adb_verify_connection(const void* handle, bool* out_verified) noexcept;

std::int32_t gb_adb_exec_shell(const void* handle,
                               const std::uint8_t* cmd_ptr,
                               std::size_t cmd_len,
                               std::uint64_t timeout_ms,
                               std::size_t max_output_bytes,
                               GbAdbShellOutput* out_result) noexcept;

std::int32_t gb_adb_deploy_daemon(const void* handle,
                                  const std::uint8_t* local_path_ptr,
                                  std::size_t local_path_len,
                                  const std::uint8_t* abi_ptr,
                                  std::size_t abi_len,
                                  const std::uint8_t* sha256_ptr,
                                  std::size_t sha256_len,
                                  bool in_native_lib_dir,
                                  std::uint32_t client_uid,
                                  GbAdbBytes* out_status) noexcept;

std::int32_t gb_adb_probe_daemon(const void* handle,
                                 std::uint32_t client_uid,
                                 GbAdbBytes* out_status) noexcept;

void gb_adb_disconnect(const void* handle) noexcept;
}

namespace {

constexpr std::int32_t kErrInvalidInput = -1;

bool copyByteArray(JNIEnv* env, jbyteArray array, std::vector<std::uint8_t>& out) noexcept {
    out.clear();
    if (array == nullptr) return false;
    const jsize length = env->GetArrayLength(array);
    if (length < 0) return false;
    if (length == 0) return true;
    try {
        out.resize(static_cast<std::size_t>(length));
    } catch (...) {
        return false;
    }
    env->GetByteArrayRegion(array, 0, length, reinterpret_cast<jbyte*>(out.data()));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        out.clear();
        return false;
    }
    return true;
}

void wipeVector(std::vector<std::uint8_t>& buffer) noexcept {
    volatile std::uint8_t* ptr = buffer.data();
    for (std::size_t i = 0; i < buffer.size(); ++i) {
        ptr[i] = 0;
    }
}

jbyteArray takeRustBytesToJni(JNIEnv* env, std::uint8_t* ptr, std::size_t len) noexcept {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(len));
    if (out != nullptr && ptr != nullptr && len > 0) {
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(ptr));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            env->DeleteLocalRef(out);
            out = nullptr;
        }
    }
    gb_adb_bytes_free(ptr, len);
    return out;
}

void writeOutInt(JNIEnv* env, jintArray target, jsize index, jint value) noexcept {
    if (target == nullptr || env->GetArrayLength(target) <= index) return;
    env->SetIntArrayRegion(target, index, 1, &value);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void writeOutLong(JNIEnv* env, jlongArray target, jsize index, jlong value) noexcept {
    if (target == nullptr || env->GetArrayLength(target) <= index) return;
    env->SetLongArrayRegion(target, index, 1, &value);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void writeOutBoolean(JNIEnv* env, jbooleanArray target, jsize index, jboolean value) noexcept {
    if (target == nullptr || env->GetArrayLength(target) <= index) return;
    env->SetBooleanArrayRegion(target, index, 1, &value);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

jlong nativeOpenEngine(JNIEnv* env,
                       jclass,
                       jbyteArray vaultPathArray,
                       jbyteArray kekArray,
                       jintArray outError) {
    std::vector<std::uint8_t> pathBytes;
    std::vector<std::uint8_t> kekBytes;
    if (!copyByteArray(env, vaultPathArray, pathBytes) ||
        !copyByteArray(env, kekArray, kekBytes) ||
        pathBytes.empty() || kekBytes.size() != 32) {
        wipeVector(kekBytes);
        writeOutInt(env, outError, 0, kErrInvalidInput);
        return 0;
    }

    std::int32_t errCode = kErrInvalidInput;
    void* handle = gb_adb_engine_open(
        pathBytes.data(), pathBytes.size(), kekBytes.data(), kekBytes.size(), &errCode);
    wipeVector(kekBytes);
    writeOutInt(env, outError, 0, errCode);
    return reinterpret_cast<jlong>(handle);
}

void nativeDestroyEngine(JNIEnv*, jclass, jlong handle) {
    gb_adb_engine_destroy(reinterpret_cast<void*>(handle));
}

jboolean nativeHasSavedPairing(JNIEnv*, jclass, jlong handle) {
    return gb_adb_has_saved_pairing(reinterpret_cast<const void*>(handle)) ? JNI_TRUE : JNI_FALSE;
}

jboolean nativeCanAutoReconnect(JNIEnv*, jclass, jlong handle, jlong nowWallMs, jint bootCount) {
    return gb_adb_can_auto_reconnect(
               reinterpret_cast<const void*>(handle),
               static_cast<std::int64_t>(nowWallMs),
               static_cast<std::int32_t>(bootCount))
               ? JNI_TRUE
               : JNI_FALSE;
}

jint nativeConnectionBlocker(JNIEnv*, jclass, jlong handle, jlong nowWallMs, jint bootCount) {
    return static_cast<jint>(gb_adb_connection_blocker(
        reinterpret_cast<const void*>(handle),
        static_cast<std::int64_t>(nowWallMs),
        static_cast<std::int32_t>(bootCount)));
}

jint nativeLastVerifiedPort(JNIEnv*, jclass, jlong handle) {
    return static_cast<jint>(gb_adb_last_verified_port(reinterpret_cast<const void*>(handle)));
}

jboolean nativeIsConnected(JNIEnv*, jclass, jlong handle) {
    return gb_adb_is_connected(reinterpret_cast<const void*>(handle)) ? JNI_TRUE : JNI_FALSE;
}

jint nativeActivePort(JNIEnv*, jclass, jlong handle) {
    return static_cast<jint>(gb_adb_active_port(reinterpret_cast<const void*>(handle)));
}

jlong nativeActiveGeneration(JNIEnv*, jclass, jlong handle) {
    return static_cast<jlong>(gb_adb_active_generation(reinterpret_cast<const void*>(handle)));
}

jboolean nativeActiveIsTls(JNIEnv*, jclass, jlong handle) {
    return gb_adb_active_is_tls(reinterpret_cast<const void*>(handle)) ? JNI_TRUE : JNI_FALSE;
}

jbyteArray nativePair(JNIEnv* env,
                      jclass,
                      jlong handle,
                      jint port,
                      jbyteArray codeArray,
                      jlong nowWallMs,
                      jint bootCount,
                      jintArray outError) {
    if (port < 1024 || port > 65535) {
        writeOutInt(env, outError, 0, kErrInvalidInput);
        return nullptr;
    }
    std::vector<std::uint8_t> codeBytes;
    if (!copyByteArray(env, codeArray, codeBytes) || codeBytes.size() != 6) {
        wipeVector(codeBytes);
        writeOutInt(env, outError, 0, kErrInvalidInput);
        return nullptr;
    }

    GbAdbBytes outGuid{nullptr, 0};
    const std::int32_t status = gb_adb_pair(
        reinterpret_cast<const void*>(handle),
        static_cast<std::uint16_t>(port),
        codeBytes.data(),
        codeBytes.size(),
        static_cast<std::int64_t>(nowWallMs),
        static_cast<std::int32_t>(bootCount),
        &outGuid);
    wipeVector(codeBytes);
    writeOutInt(env, outError, 0, status);
    if (status != 0) {
        gb_adb_bytes_free(outGuid.ptr, outGuid.len);
        return nullptr;
    }
    return takeRustBytesToJni(env, outGuid.ptr, outGuid.len);
}

jint nativeConnectTls(JNIEnv* env,
                      jclass,
                      jlong handle,
                      jint port,
                      jlong nowWallMs,
                      jint bootCount,
                      jlongArray outGeneration) {
    if (port < 1024 || port > 65535) return kErrInvalidInput;
    std::uint64_t generation = 0;
    const std::int32_t status = gb_adb_connect_tls(
        reinterpret_cast<const void*>(handle),
        static_cast<std::uint16_t>(port),
        static_cast<std::int64_t>(nowWallMs),
        static_cast<std::int32_t>(bootCount),
        &generation);
    if (status == 0) {
        writeOutLong(env, outGeneration, 0, static_cast<jlong>(generation));
    }
    return static_cast<jint>(status);
}

jint nativeConnectLegacy(JNIEnv* env,
                         jclass,
                         jlong handle,
                         jint port,
                         jlongArray outGeneration) {
    if (port < 1024 || port > 65535) return kErrInvalidInput;
    std::uint64_t generation = 0;
    const std::int32_t status = gb_adb_connect_legacy(
        reinterpret_cast<const void*>(handle),
        static_cast<std::uint16_t>(port),
        &generation);
    if (status == 0) {
        writeOutLong(env, outGeneration, 0, static_cast<jlong>(generation));
    }
    return static_cast<jint>(status);
}

jint nativeVerifyConnection(JNIEnv* env,
                            jclass,
                            jlong handle,
                            jbooleanArray outVerified) {
    bool verified = false;
    const std::int32_t status = gb_adb_verify_connection(
        reinterpret_cast<const void*>(handle), &verified);
    writeOutBoolean(env, outVerified, 0, verified ? JNI_TRUE : JNI_FALSE);
    return static_cast<jint>(status);
}

jobjectArray nativeExecShell(JNIEnv* env,
                             jclass,
                             jlong handle,
                             jbyteArray commandArray,
                             jlong timeoutMs,
                             jint maxOutputBytes,
                             jintArray outCodes) {
    if (timeoutMs <= 0 || maxOutputBytes < 128) {
        writeOutInt(env, outCodes, 0, kErrInvalidInput);
        writeOutInt(env, outCodes, 1, -1);
        return nullptr;
    }
    std::vector<std::uint8_t> cmdBytes;
    if (!copyByteArray(env, commandArray, cmdBytes) || cmdBytes.empty()) {
        writeOutInt(env, outCodes, 0, kErrInvalidInput);
        writeOutInt(env, outCodes, 1, -1);
        return nullptr;
    }

    GbAdbShellOutput output{-1, nullptr, 0, nullptr, 0};
    const std::int32_t status = gb_adb_exec_shell(
        reinterpret_cast<const void*>(handle),
        cmdBytes.data(),
        cmdBytes.size(),
        static_cast<std::uint64_t>(timeoutMs),
        static_cast<std::size_t>(maxOutputBytes),
        &output);

    writeOutInt(env, outCodes, 0, status);
    writeOutInt(env, outCodes, 1, output.exit_code);
    if (status != 0) {
        gb_adb_bytes_free(output.stdout_ptr, output.stdout_len);
        gb_adb_bytes_free(output.stderr_ptr, output.stderr_len);
        return nullptr;
    }

    jclass byteArrayClass = env->FindClass("[B");
    if (byteArrayClass == nullptr) {
        gb_adb_bytes_free(output.stdout_ptr, output.stdout_len);
        gb_adb_bytes_free(output.stderr_ptr, output.stderr_len);
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    jobjectArray pair = env->NewObjectArray(2, byteArrayClass, nullptr);
    env->DeleteLocalRef(byteArrayClass);
    if (pair == nullptr) {
        gb_adb_bytes_free(output.stdout_ptr, output.stdout_len);
        gb_adb_bytes_free(output.stderr_ptr, output.stderr_len);
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    jbyteArray stdoutArr = takeRustBytesToJni(env, output.stdout_ptr, output.stdout_len);
    jbyteArray stderrArr = takeRustBytesToJni(env, output.stderr_ptr, output.stderr_len);
    if (stdoutArr == nullptr || stderrArr == nullptr) {
        if (stdoutArr != nullptr) env->DeleteLocalRef(stdoutArr);
        if (stderrArr != nullptr) env->DeleteLocalRef(stderrArr);
        env->DeleteLocalRef(pair);
        return nullptr;
    }

    env->SetObjectArrayElement(pair, 0, stdoutArr);
    env->SetObjectArrayElement(pair, 1, stderrArr);
    env->DeleteLocalRef(stdoutArr);
    env->DeleteLocalRef(stderrArr);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(pair);
        return nullptr;
    }
    return pair;
}

jbyteArray nativeDeployDaemon(JNIEnv* env,
                              jclass,
                              jlong handle,
                              jbyteArray localPathArray,
                              jbyteArray abiArray,
                              jbyteArray sha256Array,
                              jboolean inNativeLibDir,
                              jint clientUid,
                              jintArray outError) {
    if (clientUid < 10000) {
        writeOutInt(env, outError, 0, kErrInvalidInput);
        return nullptr;
    }
    std::vector<std::uint8_t> pathBytes;
    std::vector<std::uint8_t> abiBytes;
    std::vector<std::uint8_t> shaBytes;
    if (!copyByteArray(env, localPathArray, pathBytes) ||
        !copyByteArray(env, abiArray, abiBytes) ||
        !copyByteArray(env, sha256Array, shaBytes) ||
        pathBytes.empty() || abiBytes.empty() || shaBytes.size() != 64) {
        writeOutInt(env, outError, 0, kErrInvalidInput);
        return nullptr;
    }

    GbAdbBytes outStatus{nullptr, 0};
    const std::int32_t status = gb_adb_deploy_daemon(
        reinterpret_cast<const void*>(handle),
        pathBytes.data(),
        pathBytes.size(),
        abiBytes.data(),
        abiBytes.size(),
        shaBytes.data(),
        shaBytes.size(),
        inNativeLibDir == JNI_TRUE,
        static_cast<std::uint32_t>(clientUid),
        &outStatus);
    writeOutInt(env, outError, 0, status);
    return takeRustBytesToJni(env, outStatus.ptr, outStatus.len);
}

jbyteArray nativeProbeDaemon(JNIEnv* env,
                             jclass,
                             jlong handle,
                             jint clientUid,
                             jintArray outState) {
    if (clientUid < 10000) {
        writeOutInt(env, outState, 0, kErrInvalidInput);
        return nullptr;
    }
    GbAdbBytes outStatus{nullptr, 0};
    const std::int32_t state = gb_adb_probe_daemon(
        reinterpret_cast<const void*>(handle),
        static_cast<std::uint32_t>(clientUid),
        &outStatus);
    writeOutInt(env, outState, 0, state);
    return takeRustBytesToJni(env, outStatus.ptr, outStatus.len);
}

void nativeDisconnect(JNIEnv*, jclass, jlong handle) {
    gb_adb_disconnect(reinterpret_cast<const void*>(handle));
}

JNINativeMethod kAdbMethods[] = {
    {const_cast<char*>("nativeOpenEngine"), const_cast<char*>("([B[B[I)J"), reinterpret_cast<void*>(nativeOpenEngine)},
    {const_cast<char*>("nativeDestroyEngine"), const_cast<char*>("(J)V"), reinterpret_cast<void*>(nativeDestroyEngine)},
    {const_cast<char*>("nativeHasSavedPairing"), const_cast<char*>("(J)Z"), reinterpret_cast<void*>(nativeHasSavedPairing)},
    {const_cast<char*>("nativeCanAutoReconnect"), const_cast<char*>("(JJI)Z"), reinterpret_cast<void*>(nativeCanAutoReconnect)},
    {const_cast<char*>("nativeConnectionBlocker"), const_cast<char*>("(JJI)I"), reinterpret_cast<void*>(nativeConnectionBlocker)},
    {const_cast<char*>("nativeLastVerifiedPort"), const_cast<char*>("(J)I"), reinterpret_cast<void*>(nativeLastVerifiedPort)},
    {const_cast<char*>("nativeIsConnected"), const_cast<char*>("(J)Z"), reinterpret_cast<void*>(nativeIsConnected)},
    {const_cast<char*>("nativeActivePort"), const_cast<char*>("(J)I"), reinterpret_cast<void*>(nativeActivePort)},
    {const_cast<char*>("nativeActiveGeneration"), const_cast<char*>("(J)J"), reinterpret_cast<void*>(nativeActiveGeneration)},
    {const_cast<char*>("nativeActiveIsTls"), const_cast<char*>("(J)Z"), reinterpret_cast<void*>(nativeActiveIsTls)},
    {const_cast<char*>("nativePair"), const_cast<char*>("(JI[BJI[I)[B"), reinterpret_cast<void*>(nativePair)},
    {const_cast<char*>("nativeConnectTls"), const_cast<char*>("(JIJI[J)I"), reinterpret_cast<void*>(nativeConnectTls)},
    {const_cast<char*>("nativeConnectLegacy"), const_cast<char*>("(JI[J)I"), reinterpret_cast<void*>(nativeConnectLegacy)},
    {const_cast<char*>("nativeVerifyConnection"), const_cast<char*>("(J[Z)I"), reinterpret_cast<void*>(nativeVerifyConnection)},
    {const_cast<char*>("nativeExecShell"), const_cast<char*>("(J[BJI[I)[[B"), reinterpret_cast<void*>(nativeExecShell)},
    {const_cast<char*>("nativeDeployDaemon"), const_cast<char*>("(J[B[B[BZI[I)[B"), reinterpret_cast<void*>(nativeDeployDaemon)},
    {const_cast<char*>("nativeProbeDaemon"), const_cast<char*>("(JI[I)[B"), reinterpret_cast<void*>(nativeProbeDaemon)},
    {const_cast<char*>("nativeDisconnect"), const_cast<char*>("(J)V"), reinterpret_cast<void*>(nativeDisconnect)},
};

}  // namespace

namespace gb::jni {

bool registerAdbCoreNatives(JNIEnv* env) noexcept {
    if (env == nullptr) return false;
    jclass nativeClass = env->FindClass("com/thapp/gamebooster/privileged/adb/NativeAdbCore");
    if (nativeClass == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }
    const jint registered = env->RegisterNatives(
        nativeClass,
        kAdbMethods,
        static_cast<jint>(sizeof(kAdbMethods) / sizeof(kAdbMethods[0])));
    env->DeleteLocalRef(nativeClass);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return registered == JNI_OK;
}

}  // namespace gb::jni
