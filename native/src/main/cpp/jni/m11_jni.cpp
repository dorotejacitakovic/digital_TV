// JNI granica nativnog middleware-a (libm11native.so). Korak 1: učitavanje biblioteke i verzija.
#include <jni.h>
#include <android/log.h>

#include <string>

namespace {

constexpr const char *kTag = "M11"; // isti tag kao Java middleware, da filter tag:M11 prikazuje oba ulaza

#if defined(__x86_64__)
constexpr const char *kAbi = "x86_64";
#elif defined(__aarch64__)
constexpr const char *kAbi = "arm64-v8a";
#else
constexpr const char *kAbi = "nepoznat ABI";
#endif

std::string versionText() {
    return std::string("m11native 0.1 (C++") + std::to_string(__cplusplus) + ", " + kAbi + ", clang "
            + std::to_string(__clang_major__) + "." + std::to_string(__clang_minor__) + ")";
}

} // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM *, void *) {
    __android_log_print(ANDROID_LOG_INFO, kTag, "C++: libm11native učitan – %s", versionText().c_str());
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jstring JNICALL
Java_m11_nativecore_NativeLib_version(JNIEnv *env, jclass) {
    return env->NewStringUTF(versionText().c_str());
}
