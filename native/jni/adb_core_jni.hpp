#pragma once

#include <jni.h>

namespace gb::jni {

[[nodiscard]] bool registerAdbCoreNatives(JNIEnv* env) noexcept;

}  // namespace gb::jni
