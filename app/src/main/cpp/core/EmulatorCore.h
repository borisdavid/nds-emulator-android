/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.

    nds-emulator-android is free software: you can redistribute it and/or
    modify it under the terms of the GNU General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. See the LICENSE file for details.
*/

#pragma once

#include <array>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "types.h"
#include "MultiplayerBackend.h"

namespace melonDS { class NDS; }

namespace ndsemu
{

using melonDS::u8;
using melonDS::u16;
using melonDS::u32;
using melonDS::s16;

// DS buttons, as bit positions in the mask passed to SetKeys().
// Order matches melonDS's key mask.
enum Key : u32
{
    Key_A = 0, Key_B, Key_Select, Key_Start, Key_Right, Key_Left,
    Key_Up, Key_Down, Key_R, Key_L, Key_X, Key_Y,
    Key_Count
};

constexpr int ScreenWidth = 256;
constexpr int ScreenHeight = 192;
// Both screens stacked: top screen then bottom screen.
constexpr int FramebufferPixels = ScreenWidth * ScreenHeight * 2;

struct CoreConfig
{
    bool UseJIT = true;
    int AudioSampleRate = 48000;
    // Per-install random bytes, used to give each phone its own MAC address
    // so that several emulated DS can see each other in multiplayer.
    std::array<u8, 3> MacSuffix {0x11, 0x22, 0x33};
    std::string Nickname = "Joueur";
    int Language = 2; // melonDS Firmware::Language, 2 = French
    // Render 3D graphics on a separate thread (faster on multi-core phones).
    bool Threaded3D = true;
};

// Why an Action Replay code can't be used. Values are shared with Kotlin
// (NativeCore.CHEAT_*).
enum class CheatProblem : int
{
    None = 0,
    Incomplete = 1,  // empty, half a line, or fewer data lines than announced
    Unsupported = 2, // instruction unknown to the Action Replay engine
    TooHeavy = 3,    // would do so much work per frame that the game would hang
};

// Checks a code (pairs of 32-bit words). melonDS runs codes without checking
// them: a truncated one would make it read outside the code's memory.
CheatProblem CheckCheat(const std::vector<u32>& code);

// Owns one emulated Nintendo DS. Independent from Android so it can be
// tested on a desktop. Not thread-safe except where noted: call everything
// from the emulation thread.
class EmulatorCore
{
public:
    explicit EmulatorCore(CoreConfig config);
    ~EmulatorCore();

    EmulatorCore(const EmulatorCore&) = delete;
    EmulatorCore& operator=(const EmulatorCore&) = delete;

    // Loads a .nds ROM from memory and boots it. The save file is read from
    // (and later written to) savePath. Returns false and fills error on failure.
    bool LoadROM(std::vector<u8>&& rom, const std::string& romName,
                 const std::string& savePath, std::string& error);

    bool IsRunning() const;
    void Reset();

    // Runs one emulated frame (~1/59.8 s of DS time).
    void RunFrame();

    // mask: bit N set = key N (see Key) is held down.
    void SetKeys(u32 mask);
    void Touch(int x, int y);
    void ReleaseTouch();
    void SetLidClosed(bool closed);

    // Copies both screens (ARGB8888, top then bottom) into dst, which must
    // hold FramebufferPixels values. Returns false if no frame is available.
    bool CopyFramebuffer(u32* dst);

    // Reads up to maxFrames stereo frames (interleaved s16). Thread-safe.
    int ReadAudio(s16* dst, int maxFrames);

    // Writes the save file now if the game changed it.
    void FlushSave(bool force = false);

    // Save states: a snapshot of the whole console, in melonDS's format (so
    // the files also work in melonDS on a computer). Loading a state also
    // restores the game's own save memory from the snapshot; the previous
    // save file is kept as <save>.bak. On failure, error is filled and the
    // console is left as it was.
    // background: the file is written on another thread (the snapshot itself
    // is taken right away), so the game doesn't stop while it is written;
    // write errors are then only logged.
    bool SaveState(const std::string& path, std::string& error, bool background = false);
    bool LoadState(const std::string& path, std::string& error);

    // Replaces the Action Replay codes run at every frame. Codes that
    // CheckCheat refuses are left out. Can be called before a ROM is loaded.
    // Returns the number of codes in use.
    int SetCheats(const std::vector<std::vector<u32>>& codes);

    // Plugs in (or, with nullptr, removes) the transport for the emulated DS
    // wireless. Can be done while a game runs: if the game already has its
    // wireless on, the new backend is told so.
    void SetMultiplayerBackend(std::shared_ptr<MultiplayerBackend> backend);
    MultiplayerBackend* GetMultiplayerBackend() const { return Multiplayer.get(); }
    void SetWifiPower(bool on) { WifiOn = on; }

    // Fast-forward: draw only one frame out of period (1 = every frame).
    void SetRenderPeriod(int period);
    // Whether the last frame run was drawn (and is worth showing).
    bool LastFrameDrawn() const;
    // Whether the JIT recompiler is in use (asked for, and available).
    bool IsJITEnabled() const;
    // Total time (µs) spent waiting for the other consoles (0 when alone).
    u64 NetWaitMicros() const { return Multiplayer ? Multiplayer->WaitedMicros() : 0; }

    // Called by the Platform layer.
    void OnSaveWritten(const u8* data, u32 len);
    void OnStop();

private:
    CoreConfig Config;
    std::unique_ptr<melonDS::NDS> NDS;
    std::shared_ptr<MultiplayerBackend> Multiplayer;
    bool WifiOn = false;
    std::vector<std::vector<u32>> Cheats;

    std::string RomName;
    std::string SavePath;
    std::mutex SaveLock;
    std::vector<u8> PendingSave;
    bool SaveDirty = false;
    u32 FramesSinceSaveWrite = 0;

    bool Running = false;
    int RenderPeriod = 1;
    // Background save state write (see SaveState).
    std::thread StateWriter;

    void CreateConsole();
    void ApplyCheats();
    void SyncClock();
};

}
