/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.

    nds-emulator-android is free software: you can redistribute it and/or
    modify it under the terms of the GNU General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. See the LICENSE file for details.
*/

// Implementation of melonDS's Platform interface for Android (also builds on
// desktop Linux for tests). The userdata pointer melonDS passes around is
// always our EmulatorCore.

#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>

#include <algorithm>
#include <vector>

#include <dlfcn.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "Platform.h"
#include "SPI_Firmware.h"
#include "EmulatorCore.h"
#include "PlatformPaths.h"
#include "WorkerThreads.h"

using namespace melonDS;
using ndsemu::EmulatorCore;

namespace
{
std::mutex DataDirLock;
std::string DataDir;

EmulatorCore* Core(void* userdata) { return static_cast<EmulatorCore*>(userdata); }

ndsemu::MultiplayerBackend* MP(void* userdata)
{
    auto* core = Core(userdata);
    return core ? core->GetMultiplayerBackend() : nullptr;
}
}

namespace
{
// Threads melonDS started (see Thread_Create).
std::mutex WorkerLock;
std::vector<int> Workers;
}

namespace ndsemu
{
std::vector<int> WorkerThreadIds()
{
    std::lock_guard<std::mutex> guard(WorkerLock);
    return Workers;
}

void SetDataDirectory(const std::string& dir)
{
    std::lock_guard<std::mutex> lock(DataDirLock);
    DataDir = dir;
    if (!DataDir.empty() && DataDir.back() != '/')
        DataDir += '/';
}
}

namespace melonDS::Platform
{

void SignalStop(StopReason reason, void* userdata)
{
    Log(LogLevel::Info, "Emulation stopped (reason %d)\n", (int)reason);
    if (auto* core = Core(userdata)) core->OnStop();
}

static std::string ModeString(FileMode mode, bool exists)
{
    std::string m;
    if (mode & FileMode::Append) m = "a";
    else if (!(mode & FileMode::Write)) m = "r";
    else if (mode & FileMode::NoCreate) m = "r";
    else if ((mode & FileMode::Preserve) && exists) m = "r";
    else m = "w";

    if ((mode & FileMode::ReadWrite) == FileMode::ReadWrite) m += '+';
    if (!(mode & FileMode::Text)) m += 'b';
    return m;
}

FileHandle* OpenFile(const std::string& path, FileMode mode)
{
    if ((mode & (FileMode::ReadWrite | FileMode::Append)) == FileMode::None)
        return nullptr;

    bool exists = access(path.c_str(), F_OK) == 0;
    if ((mode & FileMode::NoCreate) && !exists)
        return nullptr;

    FILE* f = fopen(path.c_str(), ModeString(mode, exists).c_str());
    return reinterpret_cast<FileHandle*>(f);
}

std::string GetLocalFilePath(const std::string& filename)
{
    if (!filename.empty() && filename[0] == '/')
        return filename;
    std::lock_guard<std::mutex> lock(DataDirLock);
    return DataDir + filename;
}

FileHandle* OpenLocalFile(const std::string& path, FileMode mode)
{
    return OpenFile(GetLocalFilePath(path), mode);
}

bool FileExists(const std::string& name)
{
    return access(name.c_str(), F_OK) == 0;
}

bool LocalFileExists(const std::string& name)
{
    return FileExists(GetLocalFilePath(name));
}

bool CheckFileWritable(const std::string& filepath)
{
    if (FileExists(filepath))
        return access(filepath.c_str(), W_OK) == 0;

    std::string dir = filepath.substr(0, filepath.find_last_of('/'));
    if (dir.empty()) dir = ".";
    return access(dir.c_str(), W_OK) == 0;
}

bool CheckLocalFileWritable(const std::string& filepath)
{
    return CheckFileWritable(GetLocalFilePath(filepath));
}

bool CloseFile(FileHandle* file)
{
    return fclose(reinterpret_cast<FILE*>(file)) == 0;
}

bool IsEndOfFile(FileHandle* file)
{
    return feof(reinterpret_cast<FILE*>(file)) != 0;
}

bool FileReadLine(char* str, int count, FileHandle* file)
{
    return fgets(str, count, reinterpret_cast<FILE*>(file)) != nullptr;
}

u64 FilePosition(FileHandle* file)
{
    return (u64)ftello(reinterpret_cast<FILE*>(file));
}

bool FileSeek(FileHandle* file, s64 offset, FileSeekOrigin origin)
{
    int whence = SEEK_SET;
    if (origin == FileSeekOrigin::Current) whence = SEEK_CUR;
    else if (origin == FileSeekOrigin::End) whence = SEEK_END;
    return fseeko(reinterpret_cast<FILE*>(file), (off_t)offset, whence) == 0;
}

void FileRewind(FileHandle* file)
{
    rewind(reinterpret_cast<FILE*>(file));
}

u64 FileRead(void* data, u64 size, u64 count, FileHandle* file)
{
    return fread(data, size, count, reinterpret_cast<FILE*>(file));
}

bool FileFlush(FileHandle* file)
{
    return fflush(reinterpret_cast<FILE*>(file)) == 0;
}

u64 FileWrite(const void* data, u64 size, u64 count, FileHandle* file)
{
    return fwrite(data, size, count, reinterpret_cast<FILE*>(file));
}

u64 FileWriteFormatted(FileHandle* file, const char* fmt, ...)
{
    va_list args;
    va_start(args, fmt);
    int ret = vfprintf(reinterpret_cast<FILE*>(file), fmt, args);
    va_end(args);
    return ret < 0 ? 0 : (u64)ret;
}

u64 FileLength(FileHandle* file)
{
    FILE* f = reinterpret_cast<FILE*>(file);
    off_t pos = ftello(f);
    fseeko(f, 0, SEEK_END);
    off_t len = ftello(f);
    fseeko(f, pos, SEEK_SET);
    return (u64)len;
}

void Log(LogLevel level, const char* fmt, ...)
{
    if (!fmt) return;
    va_list args;
    va_start(args, fmt);
#ifdef __ANDROID__
    int prio = ANDROID_LOG_DEBUG;
    switch (level)
    {
    case LogLevel::Info: prio = ANDROID_LOG_INFO; break;
    case LogLevel::Warn: prio = ANDROID_LOG_WARN; break;
    case LogLevel::Error: prio = ANDROID_LOG_ERROR; break;
    default: break;
    }
    __android_log_vprint(prio, "melonDS", fmt, args);
#else
    if (level != LogLevel::Debug)
        vfprintf(stderr, fmt, args);
#endif
    va_end(args);
}

// ---- Threads and synchronisation ----

Thread* Thread_Create(std::function<void()> func)
{
    // melonDS's own threads (the 3D renderer) do as much work per frame as
    // the emulation thread: give them the same high priority, and remember
    // their ids so the app can ask Android to keep their CPU fast.
    return reinterpret_cast<Thread*>(new std::thread([func = std::move(func)]() {
        int tid = (int)syscall(SYS_gettid);
        setpriority(PRIO_PROCESS, tid, -8);
        {
            std::lock_guard<std::mutex> guard(WorkerLock);
            Workers.push_back(tid);
        }
        func();
        std::lock_guard<std::mutex> guard(WorkerLock);
        Workers.erase(std::remove(Workers.begin(), Workers.end(), tid), Workers.end());
    }));
}

void Thread_Free(Thread* thread)
{
    auto* t = reinterpret_cast<std::thread*>(thread);
    if (t->joinable()) t->detach();
    delete t;
}

void Thread_Wait(Thread* thread)
{
    auto* t = reinterpret_cast<std::thread*>(thread);
    if (t->joinable()) t->join();
}

struct SemaphoreImpl
{
    std::mutex Lock;
    std::condition_variable Cond;
    int Count = 0;
};

Semaphore* Semaphore_Create()
{
    return reinterpret_cast<Semaphore*>(new SemaphoreImpl());
}

void Semaphore_Free(Semaphore* sema)
{
    delete reinterpret_cast<SemaphoreImpl*>(sema);
}

void Semaphore_Reset(Semaphore* sema)
{
    auto* s = reinterpret_cast<SemaphoreImpl*>(sema);
    std::lock_guard<std::mutex> lock(s->Lock);
    s->Count = 0;
}

void Semaphore_Wait(Semaphore* sema)
{
    auto* s = reinterpret_cast<SemaphoreImpl*>(sema);
    std::unique_lock<std::mutex> lock(s->Lock);
    s->Cond.wait(lock, [s] { return s->Count > 0; });
    s->Count--;
}

bool Semaphore_TryWait(Semaphore* sema, int timeout_ms)
{
    auto* s = reinterpret_cast<SemaphoreImpl*>(sema);
    std::unique_lock<std::mutex> lock(s->Lock);
    if (timeout_ms <= 0)
    {
        if (s->Count <= 0) return false;
    }
    else if (!s->Cond.wait_for(lock, std::chrono::milliseconds(timeout_ms),
                               [s] { return s->Count > 0; }))
    {
        return false;
    }
    s->Count--;
    return true;
}

void Semaphore_Post(Semaphore* sema, int count)
{
    auto* s = reinterpret_cast<SemaphoreImpl*>(sema);
    {
        std::lock_guard<std::mutex> lock(s->Lock);
        s->Count += count;
    }
    if (count == 1) s->Cond.notify_one();
    else s->Cond.notify_all();
}

Mutex* Mutex_Create()
{
    return reinterpret_cast<Mutex*>(new std::mutex());
}

void Mutex_Free(Mutex* mutex)
{
    delete reinterpret_cast<std::mutex*>(mutex);
}

void Mutex_Lock(Mutex* mutex)
{
    reinterpret_cast<std::mutex*>(mutex)->lock();
}

void Mutex_Unlock(Mutex* mutex)
{
    reinterpret_cast<std::mutex*>(mutex)->unlock();
}

bool Mutex_TryLock(Mutex* mutex)
{
    return reinterpret_cast<std::mutex*>(mutex)->try_lock();
}

void Sleep(u64 usecs)
{
    std::this_thread::sleep_for(std::chrono::microseconds(usecs));
}

u64 GetMSCount()
{
    using namespace std::chrono;
    return (u64)duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

u64 GetUSCount()
{
    using namespace std::chrono;
    return (u64)duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count();
}

// ---- Saves ----

void WriteNDSSave(const u8* savedata, u32 savelen, u32 writeoffset, u32 writelen, void* userdata)
{
    if (auto* core = Core(userdata)) core->OnSaveWritten(savedata, savelen);
}

void WriteGBASave(const u8* savedata, u32 savelen, u32 writeoffset, u32 writelen, void* userdata)
{
    // GBA slot is not supported yet.
}

void WriteFirmware(const Firmware& firmware, u32 writeoffset, u32 writelen, void* userdata)
{
    // The firmware is regenerated at each start; user settings come from the app.
}

void WriteDateTime(int year, int month, int day, int hour, int minute, int second, void* userdata)
{
    // The clock always follows the phone's clock.
}

// ---- Local multiplayer (DS wireless), forwarded to the pluggable backend ----

void MP_Begin(void* userdata)
{
    if (auto* core = Core(userdata)) core->SetWifiPower(true);
    if (auto* mp = MP(userdata)) mp->Begin();
}

void MP_End(void* userdata)
{
    if (auto* core = Core(userdata)) core->SetWifiPower(false);
    if (auto* mp = MP(userdata)) mp->End();
}

int MP_SendPacket(u8* data, int len, u64 timestamp, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->SendPacket(data, len, timestamp) : 0;
}

int MP_RecvPacket(u8* data, u64* timestamp, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->RecvPacket(data, timestamp) : 0;
}

int MP_SendCmd(u8* data, int len, u64 timestamp, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->SendCmd(data, len, timestamp) : 0;
}

int MP_SendReply(u8* data, int len, u64 timestamp, u16 aid, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->SendReply(data, len, timestamp, aid) : 0;
}

int MP_SendAck(u8* data, int len, u64 timestamp, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->SendAck(data, len, timestamp) : 0;
}

int MP_RecvHostPacket(u8* data, u64* timestamp, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->RecvHostPacket(data, timestamp) : 0;
}

u16 MP_RecvReplies(u8* data, u64 timestamp, u16 aidmask, void* userdata)
{
    auto* mp = MP(userdata);
    return mp ? mp->RecvReplies(data, timestamp, aidmask) : 0;
}

// ---- Nintendo Wi-Fi Connection (internet access point): not supported ----

int Net_SendPacket(u8* data, int len, void* userdata)
{
    return 0;
}

int Net_RecvPacket(u8* data, void* userdata)
{
    return 0;
}

// ---- Camera / microphone (DSi camera, DS mic): silent for now ----

void Camera_Start(int num, void* userdata) {}
void Camera_Stop(int num, void* userdata) {}

void Camera_CaptureFrame(int num, u32* frame, int width, int height, bool yuv, void* userdata)
{
    memset(frame, 0, (size_t)width * height * sizeof(u32) / (yuv ? 2 : 1));
}

void Mic_Start(void* userdata) {}
void Mic_Stop(void* userdata) {}

int Mic_ReadInput(s16* data, int maxlength, void* userdata)
{
    return 0;
}

// ---- DSi AAC decoder (only used by DSi software): not available ----

AACDecoder* AAC_Init()
{
    return nullptr;
}

void AAC_DeInit(AACDecoder* dec) {}

bool AAC_Configure(AACDecoder* dec, int frequency, int channels)
{
    return false;
}

bool AAC_DecodeFrame(AACDecoder* dec, const void* input, int inputlen, void* output, int outputlen)
{
    return false;
}

// ---- Slot-2 add-ons (rumble pak, etc.) ----

bool Addon_KeyDown(KeyType type, void* userdata)
{
    return false;
}

void Addon_RumbleStart(u32 len, void* userdata) {}
void Addon_RumbleStop(void* userdata) {}

float Addon_MotionQuery(MotionQueryType type, void* userdata)
{
    return 0.0f;
}

// ---- Dynamic libraries ----

DynamicLibrary* DynamicLibrary_Load(const char* lib)
{
    return reinterpret_cast<DynamicLibrary*>(dlopen(lib, RTLD_NOW | RTLD_LOCAL));
}

void DynamicLibrary_Unload(DynamicLibrary* lib)
{
    if (lib) dlclose(lib);
}

void* DynamicLibrary_LoadFunction(DynamicLibrary* lib, const char* name)
{
    return lib ? dlsym(lib, name) : nullptr;
}

}
