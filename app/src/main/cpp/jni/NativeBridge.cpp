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
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include <unistd.h>

#include "EmulatorCore.h"
#include "PlatformPaths.h"
#include "RelayBackend.h"
#include "WorkerThreads.h"

using namespace ndsemu;

namespace
{
std::vector<u32> ToWords(JNIEnv* env, jintArray array)
{
    std::vector<u32> out(array ? env->GetArrayLength(array) : 0);
    if (!out.empty())
        env->GetIntArrayRegion(array, 0, (jsize)out.size(), reinterpret_cast<jint*>(out.data()));
    return out;
}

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

// Online play: a RelayBackend whose outgoing messages go to a Kotlin object
// (NativeRelay.onNativeSend), which writes them to the WebSocket.
struct RelayHandle
{
    struct Sink
    {
        std::mutex Lock;
        JavaVM* VM = nullptr;
        jobject Object = nullptr; // global ref, null once destroyed
        jmethodID Method = nullptr;
    };
    std::shared_ptr<Sink> Out = std::make_shared<Sink>();
    std::shared_ptr<RelayBackend> Backend;
};

RelayHandle* RelayFromHandle(jlong handle)
{
    return reinterpret_cast<RelayHandle*>(handle);
}

void SendToSink(RelayHandle::Sink& sink, const u8* data, size_t len)
{
    std::lock_guard<std::mutex> guard(sink.Lock);
    if (!sink.Object) return;
    JNIEnv* env = nullptr;
    // Called from the emulation thread or the network thread: both are Java
    // threads, already attached to the VM.
    if (sink.VM->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) return;
    jbyteArray array = env->NewByteArray((jsize)len);
    if (!array) return;
    env->SetByteArrayRegion(array, 0, (jsize)len, reinterpret_cast<const jbyte*>(data));
    env->CallVoidMethod(sink.Object, sink.Method, array);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(array);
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

JNIEXPORT void JNICALL JNI_FN(nativeSetRenderPeriod)(JNIEnv*, jobject, jlong handle, jint period)
{
    FromHandle(handle)->SetRenderPeriod(period);
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeLastFrameDrawn)(JNIEnv*, jobject, jlong handle)
{
    return FromHandle(handle)->LastFrameDrawn();
}

JNIEXPORT jlong JNICALL JNI_FN(nativeNetWaitMicros)(JNIEnv*, jobject, jlong handle)
{
    return (jlong)FromHandle(handle)->NetWaitMicros();
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeIsJitEnabled)(JNIEnv*, jobject, jlong handle)
{
    return FromHandle(handle)->IsJITEnabled();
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
JNIEXPORT jstring JNICALL JNI_FN(nativeSaveState)(JNIEnv* env, jobject, jlong handle, jstring path,
                                                 jboolean background)
{
    std::string error;
    if (FromHandle(handle)->SaveState(ToString(env, path), error, background)) return nullptr;
    return env->NewStringUTF(error.c_str());
}

JNIEXPORT jstring JNICALL JNI_FN(nativeLoadState)(JNIEnv* env, jobject, jlong handle, jstring path)
{
    std::string error;
    if (FromHandle(handle)->LoadState(ToString(env, path), error)) return nullptr;
    return env->NewStringUTF(error.c_str());
}

JNIEXPORT jint JNICALL JNI_FN(nativeCheckCheat)(JNIEnv* env, jclass, jintArray code)
{
    return (jint)CheckCheat(ToWords(env, code));
}

JNIEXPORT jint JNICALL JNI_FN(nativeSetCheats)(JNIEnv* env, jobject, jlong handle, jobjectArray codes)
{
    std::vector<std::vector<u32>> list;
    jsize count = env->GetArrayLength(codes);
    for (jsize i = 0; i < count; i++)
    {
        auto code = (jintArray)env->GetObjectArrayElement(codes, i);
        list.push_back(ToWords(env, code));
        env->DeleteLocalRef(code);
    }
    return FromHandle(handle)->SetCheats(list);
}

JNIEXPORT void JNICALL JNI_FN(nativeAttachRelay)(JNIEnv*, jobject, jlong handle, jlong relay)
{
    auto* r = RelayFromHandle(relay);
    FromHandle(handle)->SetMultiplayerBackend(r ? r->Backend : nullptr);
}

JNIEXPORT jintArray JNICALL JNI_FN(nativeWorkerThreadIds)(JNIEnv* env, jclass)
{
    std::vector<int> ids = ndsemu::WorkerThreadIds();
    jintArray out = env->NewIntArray((jsize)ids.size());
    if (out && !ids.empty())
        env->SetIntArrayRegion(out, 0, (jsize)ids.size(), reinterpret_cast<const jint*>(ids.data()));
    return out;
}

#define RELAY_FN(name) Java_io_github_borisdavid_ndsemu_net_NativeRelay_##name

JNIEXPORT jlong JNICALL RELAY_FN(nativeCreate)(JNIEnv* env, jobject self)
{
    auto* r = new RelayHandle();
    env->GetJavaVM(&r->Out->VM);
    r->Out->Object = env->NewGlobalRef(self);
    jclass cls = env->GetObjectClass(self);
    r->Out->Method = env->GetMethodID(cls, "onNativeSend", "([B)V");
    env->DeleteLocalRef(cls);
    std::shared_ptr<RelayHandle::Sink> sink = r->Out;
    r->Backend = std::make_shared<RelayBackend>([sink](const u8* data, size_t len) {
        SendToSink(*sink, data, len);
    });
    return reinterpret_cast<jlong>(r);
}

JNIEXPORT void JNICALL RELAY_FN(nativeDestroy)(JNIEnv* env, jobject, jlong handle)
{
    auto* r = RelayFromHandle(handle);
    {
        std::lock_guard<std::mutex> guard(r->Out->Lock);
        env->DeleteGlobalRef(r->Out->Object);
        r->Out->Object = nullptr;
    }
    // The backend may still be referenced by an emulator until it is
    // detached; it then simply stops sending.
    r->Backend->SetLocalId(-1);
    delete r;
}

JNIEXPORT void JNICALL RELAY_FN(nativeSetLocalId)(JNIEnv*, jobject, jlong handle, jint id)
{
    RelayFromHandle(handle)->Backend->SetLocalId(id);
}

JNIEXPORT void JNICALL RELAY_FN(nativeSetTimeout)(JNIEnv*, jobject, jlong handle, jint ms)
{
    RelayFromHandle(handle)->Backend->SetTimeoutMs(ms);
}

JNIEXPORT void JNICALL RELAY_FN(nativeSetStale)(JNIEnv*, jobject, jlong handle, jint ms)
{
    RelayFromHandle(handle)->Backend->SetStaleMs(ms);
}

JNIEXPORT jintArray JNICALL RELAY_FN(nativeStats)(JNIEnv* env, jobject, jlong handle)
{
    jint stats[RelayBackend::Stat_Count];
    int values[RelayBackend::Stat_Count];
    RelayFromHandle(handle)->Backend->GetStats(values);
    for (int i = 0; i < RelayBackend::Stat_Count; i++) stats[i] = values[i];
    jintArray out = env->NewIntArray(RelayBackend::Stat_Count);
    if (out) env->SetIntArrayRegion(out, 0, RelayBackend::Stat_Count, stats);
    return out;
}

JNIEXPORT jint JNICALL RELAY_FN(nativeConnectedMask)(JNIEnv*, jobject, jlong handle)
{
    return RelayFromHandle(handle)->Backend->GetConnectedMask();
}

JNIEXPORT void JNICALL RELAY_FN(nativeReceive)(JNIEnv* env, jobject, jlong handle, jbyteArray data)
{
    jsize len = env->GetArrayLength(data);
    jbyte* bytes = env->GetByteArrayElements(data, nullptr);
    if (!bytes) return;
    RelayFromHandle(handle)->Backend->OnMessage(reinterpret_cast<const u8*>(bytes), (size_t)len);
    env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
}

}
