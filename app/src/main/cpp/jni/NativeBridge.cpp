/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.

    nds-emulator-android is free software: you can redistribute it and/or
    modify it under the terms of the GNU General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. See the LICENSE file for details.
*/

// JNI glue between io.github.borisdavid.ndsemu.core.NativeCore (Kotlin) and
// EmulatorCore (C++). Keep this file thin: logic belongs in EmulatorCore.

#include <jni.h>

#include <cerrno>
#include <string>
#include <vector>

#include <unistd.h>

#include "EmulatorCore.h"
#include "PlatformPaths.h"

using namespace ndsemu;

namespace
{
EmulatorCore* FromHandle(jlong handle)
{
    return reinterpret_cast<EmulatorCore*>(handle);
}

std::string ToString(JNIEnv* env, jstring str)
{
    if (!str) return {};
    const char* chars = env->GetStringUTFChars(str, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(str, chars);
    return out;
}

// Reads a whole file descriptor (from Android's Storage Access Framework).
// Takes ownership of fd and closes it.
bool ReadFd(int fd, std::vector<u8>& out)
{
    out.clear();
    std::vector<u8> chunk(1 << 20);
    for (;;)
    {
        ssize_t n = read(fd, chunk.data(), chunk.size());
        if (n < 0)
        {
            if (errno == EINTR) continue;
            close(fd);
            return false;
        }
        if (n == 0) break;
        out.insert(out.end(), chunk.begin(), chunk.begin() + n);
        if (out.size() > 0x40000000) // 1 GiB: bigger than any DS cartridge
        {
            close(fd);
            return false;
        }
    }
    close(fd);
    return true;
}
}

#define JNI_FN(name) Java_io_github_borisdavid_ndsemu_core_NativeCore_##name

extern "C" {

JNIEXPORT jlong JNICALL JNI_FN(nativeCreate)(JNIEnv* env, jobject, jstring dataDir,
                                              jboolean useJit, jint sampleRate,
                                              jbyteArray macSuffix, jstring nickname,
                                              jint language, jboolean threaded3D)
{
    SetDataDirectory(ToString(env, dataDir));

    CoreConfig config;
    config.UseJIT = useJit;
    config.AudioSampleRate = sampleRate;
    config.Nickname = ToString(env, nickname);
    config.Language = language;
    config.Threaded3D = threaded3D;
    if (macSuffix && env->GetArrayLength(macSuffix) >= 3)
    {
        jbyte bytes[3];
        env->GetByteArrayRegion(macSuffix, 0, 3, bytes);
        for (int i = 0; i < 3; i++) config.MacSuffix[i] = (u8)bytes[i];
    }
    return reinterpret_cast<jlong>(new EmulatorCore(std::move(config)));
}

JNIEXPORT void JNICALL JNI_FN(nativeDestroy)(JNIEnv*, jobject, jlong handle)
{
    delete FromHandle(handle);
}

// Returns null on success, or a user-facing error message.
JNIEXPORT jstring JNICALL JNI_FN(nativeLoadRomFd)(JNIEnv* env, jobject, jlong handle, jint fd,
                                                   jstring romName, jstring savePath)
{
    std::vector<u8> rom;
    if (!ReadFd(fd, rom))
        return env->NewStringUTF("Impossible de lire le fichier de la ROM.");

    std::string error;
    if (!FromHandle(handle)->LoadROM(std::move(rom), ToString(env, romName),
                                     ToString(env, savePath), error))
        return env->NewStringUTF(error.c_str());
    return nullptr;
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeIsRunning)(JNIEnv*, jobject, jlong handle)
{
    return FromHandle(handle)->IsRunning();
}

JNIEXPORT void JNICALL JNI_FN(nativeReset)(JNIEnv*, jobject, jlong handle)
{
    FromHandle(handle)->Reset();
}

JNIEXPORT void JNICALL JNI_FN(nativeRunFrame)(JNIEnv*, jobject, jlong handle)
{
    FromHandle(handle)->RunFrame();
}

JNIEXPORT void JNICALL JNI_FN(nativeSetKeys)(JNIEnv*, jobject, jlong handle, jint mask)
{
    FromHandle(handle)->SetKeys((u32)mask);
}

JNIEXPORT void JNICALL JNI_FN(nativeTouch)(JNIEnv*, jobject, jlong handle, jint x, jint y)
{
    FromHandle(handle)->Touch(x, y);
}

JNIEXPORT void JNICALL JNI_FN(nativeReleaseTouch)(JNIEnv*, jobject, jlong handle)
{
    FromHandle(handle)->ReleaseTouch();
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeCopyFramebuffer)(JNIEnv* env, jobject, jlong handle,
                                                          jintArray dst)
{
    if (env->GetArrayLength(dst) < FramebufferPixels) return JNI_FALSE;
    jint* pixels = env->GetIntArrayElements(dst, nullptr);
    bool ok = FromHandle(handle)->CopyFramebuffer(reinterpret_cast<u32*>(pixels));
    env->ReleaseIntArrayElements(dst, pixels, ok ? 0 : JNI_ABORT);
    return ok;
}

// dst holds interleaved stereo samples; returns the number of stereo frames read.
JNIEXPORT jint JNICALL JNI_FN(nativeReadAudio)(JNIEnv* env, jobject, jlong handle,
                                                jshortArray dst)
{
    jsize maxFrames = env->GetArrayLength(dst) / 2;
    jshort* samples = env->GetShortArrayElements(dst, nullptr);
    int frames = FromHandle(handle)->ReadAudio(reinterpret_cast<s16*>(samples), maxFrames);
    env->ReleaseShortArrayElements(dst, samples, 0);
    return frames;
}

JNIEXPORT void JNICALL JNI_FN(nativeFlushSave)(JNIEnv*, jobject, jlong handle)
{
    FromHandle(handle)->FlushSave(true);
}

// Both return null on success, or a user-facing error message.
JNIEXPORT jstring JNICALL JNI_FN(nativeSaveState)(JNIEnv* env, jobject, jlong handle, jstring path)
{
    std::string error;
    if (FromHandle(handle)->SaveState(ToString(env, path), error)) return nullptr;
    return env->NewStringUTF(error.c_str());
}

JNIEXPORT jstring JNICALL JNI_FN(nativeLoadState)(JNIEnv* env, jobject, jlong handle, jstring path)
{
    std::string error;
    if (FromHandle(handle)->LoadState(ToString(env, path), error)) return nullptr;
    return env->NewStringUTF(error.c_str());
}

}
