#pragma once

#include <jni.h>

namespace gb::jni {

[[nodiscard]] bool registerIpcCodecNatives(JNIEnv* env) noexcept;

}  // namespace gb::jni
