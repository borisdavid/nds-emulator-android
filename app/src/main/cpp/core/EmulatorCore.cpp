/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.

    nds-emulator-android is free software: you can redistribute it and/or
    modify it under the terms of the GNU General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. See the LICENSE file for details.
*/

#include "EmulatorCore.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <ctime>

#include "Args.h"
#include "NDS.h"
#include "NDSCart.h"
#include "Platform.h"
#include "SPI_Firmware.h"
#include "Savestate.h"
#include "SkipRenderer.h"

using namespace melonDS;

namespace ndsemu
{

// Write the save file once the game has stopped writing to it for this many
// frames (about one second), so a burst of writes ends up as one file write.
constexpr u32 SaveFlushDelayFrames = 60;

EmulatorCore::EmulatorCore(CoreConfig config) : Config(std::move(config))
{
}

EmulatorCore::~EmulatorCore()
{
    if (StateWriter.joinable()) StateWriter.join();
    FlushSave(true);
    if (NDS)
        NDS->Stop();
    NDS.reset();
}

static Firmware MakeFirmware(const CoreConfig& config)
{
    // Generated firmware: no dump of a real DS firmware is needed.
    Firmware firmware(0);

    auto& user = firmware.GetEffectiveUserData();

    // Nickname: convert the (ASCII/Latin-1 subset of the) UTF-8 name.
    std::u16string nick;
    for (unsigned char c : config.Nickname)
    {
        if (nick.size() >= 10) break;
        if (c < 0x80) nick.push_back(c);
    }
    if (nick.empty()) nick = u"Joueur";
    memcpy(user.Nickname, nick.data(), nick.size() * sizeof(char16_t));
    user.NameLength = (u16)nick.size();

    if (config.Language >= 0 && config.Language < Firmware::Language::Chinese)
    {
        user.Settings &= ~Firmware::Language::Reserved;
        user.Settings |= (Firmware::Language)config.Language;
    }

    // Unique MAC per phone, so several emulated consoles can find each other.
    auto& header = firmware.GetHeader();
    MacAddress mac = header.MacAddr;
    mac[3] = config.MacSuffix[0];
    mac[4] = config.MacSuffix[1];
    mac[5] = config.MacSuffix[2];
    mac[0] &= 0xFC;
    header.MacAddr = mac;
    header.UpdateChecksum();

    firmware.UpdateChecksums();
    return firmware;
}

void EmulatorCore::CreateConsole()
{
    NDSArgs args {};
    args.Firmware = MakeFirmware(Config);
#ifdef JIT_ENABLED
    if (Config.UseJIT)
        args.JIT = JITArgs();
    else
        args.JIT = std::nullopt;
#else
    args.JIT = std::nullopt;
#endif
    args.OutputSampleRate = (double)Config.AudioSampleRate;
    args.Interpolation = AudioInterpolation::Cubic;

    NDS = std::make_unique<melonDS::NDS>(std::move(args), this);
    NDS->SPI.GetPowerMan()->SetBatteryLevelOkay(true);
    // Software renderer that can skip frames while fast-forwarding.
    auto renderer = std::make_unique<SkipRenderer>(*NDS);
    renderer->SetPeriod(RenderPeriod);
    NDS->GPU.SetRenderer(std::move(renderer));

    RendererSettings renderSettings {};
    renderSettings.ScaleFactor = 1;
    renderSettings.Threaded = Config.Threaded3D;
    NDS->GetRenderer().SetRenderSettings(renderSettings);
    ApplyCheats();
}

void EmulatorCore::SyncClock()
{
    time_t now = time(nullptr);
    struct tm local {};
    localtime_r(&now, &local);
    NDS->RTC.SetDateTime(local.tm_year + 1900, local.tm_mon + 1, local.tm_mday,
                         local.tm_hour, local.tm_min, local.tm_sec);
}

static std::vector<u8> ReadWholeFile(const std::string& path)
{
    std::vector<u8> data;
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return data;
    fseek(f, 0, SEEK_END);
    long len = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (len > 0)
    {
        data.resize((size_t)len);
        if (fread(data.data(), 1, data.size(), f) != data.size())
            data.clear();
    }
    fclose(f);
    return data;
}

bool EmulatorCore::LoadROM(std::vector<u8>&& rom, const std::string& romName,
                           const std::string& savePath, std::string& error)
{
    FlushSave(true);

    if (rom.size() < 0x200 || rom.size() > 0x40000000)
    {
        error = "Ce fichier n'est pas une ROM Nintendo DS valide.";
        return false;
    }

    SavePath = savePath;
    RomName = romName;
    std::vector<u8> save = savePath.empty() ? std::vector<u8>() : ReadWholeFile(savePath);

    NDSCart::NDSCartArgs cartArgs {};
    if (!save.empty())
    {
        cartArgs.SRAM = std::make_unique<u8[]>(save.size());
        memcpy(cartArgs.SRAM.get(), save.data(), save.size());
        cartArgs.SRAMLength = (u32)save.size();
    }

    u32 romLen = (u32)rom.size();
    auto romData = std::make_unique<u8[]>(romLen);
    memcpy(romData.get(), rom.data(), romLen);
    rom.clear();
    rom.shrink_to_fit();

    auto cart = NDSCart::ParseROM(std::move(romData), romLen, this, std::move(cartArgs));
    if (!cart)
    {
        error = "Impossible de lire la ROM (fichier corrompu ou format non supporté).";
        return false;
    }

    if (!NDS)
        CreateConsole();
    else
        NDS->Stop();

    {
        std::lock_guard<std::mutex> lock(SaveLock);
        PendingSave.clear();
        SaveDirty = false;
    }

    NDS->SetNDSCart(std::move(cart));
    NDS->Reset();
    // The free BIOS replacement cannot run the DS boot menu, so games are
    // always started directly.
    NDS->SetupDirectBoot(romName);
    SyncClock();
    NDS->Start();
    Running = true;
    return true;
}

bool EmulatorCore::IsRunning() const
{
    return Running && NDS && NDS->IsRunning();
}

void EmulatorCore::Reset()
{
    if (!NDS || !NDS->GetNDSCart()) return;
    FlushSave(true);
    // The rebooted console starts with its wireless off.
    if (WifiOn && Multiplayer) Multiplayer->End();
    WifiOn = false;
    NDS->Reset();
    NDS->SetupDirectBoot(RomName);
    SyncClock();
    NDS->Start();
    Running = true;
}

void EmulatorCore::RunFrame()
{
    if (!IsRunning()) return;
    NDS->RunFrame();

    bool flush = false;
    {
        std::lock_guard<std::mutex> lock(SaveLock);
        if (SaveDirty && ++FramesSinceSaveWrite >= SaveFlushDelayFrames)
            flush = true;
    }
    if (flush) FlushSave();
}

void EmulatorCore::SetKeys(u32 mask)
{
    if (!NDS) return;
    // melonDS wants 0 = pressed.
    NDS->SetKeyMask(~mask & 0xFFF);
}

void EmulatorCore::Touch(int x, int y)
{
    if (!NDS) return;
    x = std::clamp(x, 0, ScreenWidth - 1);
    y = std::clamp(y, 0, ScreenHeight - 1);
    NDS->TouchScreen((u16)x, (u16)y);
}

void EmulatorCore::ReleaseTouch()
{
    if (NDS) NDS->ReleaseScreen();
}

void EmulatorCore::SetLidClosed(bool closed)
{
    if (NDS) NDS->SetLidClosed(closed);
}

bool EmulatorCore::CopyFramebuffer(u32* dst)
{
    if (!NDS) return false;
    void* top = nullptr;
    void* bottom = nullptr;
    if (!NDS->GPU.GetFramebuffers(&top, &bottom) || !top || !bottom)
        return false;

    constexpr size_t screenBytes = ScreenWidth * ScreenHeight * sizeof(u32);
    memcpy(dst, top, screenBytes);
    memcpy(dst + ScreenWidth * ScreenHeight, bottom, screenBytes);
    // melonDS gives BGRA with an undefined alpha byte: force opaque so the
    // pixels can be used directly as Android ARGB_8888 colors.
    for (int i = 0; i < FramebufferPixels; i++)
        dst[i] |= 0xFF000000;
    return true;
}

int EmulatorCore::ReadAudio(s16* dst, int maxFrames)
{
    if (!NDS) return 0;
    return NDS->SPU.ReadOutput(dst, maxFrames);
}

void EmulatorCore::OnSaveWritten(const u8* data, u32 len)
{
    std::lock_guard<std::mutex> lock(SaveLock);
    PendingSave.assign(data, data + len);
    SaveDirty = true;
    FramesSinceSaveWrite = 0;
}

void EmulatorCore::FlushSave(bool force)
{
    std::vector<u8> data;
    {
        std::lock_guard<std::mutex> lock(SaveLock);
        if (!SaveDirty) return;
        if (!force && FramesSinceSaveWrite < SaveFlushDelayFrames) return;
        data = PendingSave;
        SaveDirty = false;
    }
    if (SavePath.empty() || data.empty()) return;

    // Write to a temporary file first so a crash never leaves a half-written save.
    std::string tmp = SavePath + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f)
    {
        Platform::Log(Platform::LogLevel::Error, "Cannot write save %s\n", tmp.c_str());
        return;
    }
    bool ok = fwrite(data.data(), 1, data.size(), f) == data.size();
    ok = (fflush(f) == 0) && ok;
    fclose(f);
    if (ok)
        rename(tmp.c_str(), SavePath.c_str());
    else
        Platform::Log(Platform::LogLevel::Error, "Short write on save %s\n", tmp.c_str());
}

static bool WriteWholeFile(const std::string& path, const void* data, size_t len)
{
    // Temporary file + rename: a crash never leaves a half-written file.
    std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f) return false;
    bool ok = fwrite(data, 1, len, f) == len;
    ok = (fflush(f) == 0) && ok;
    fclose(f);
    if (!ok || rename(tmp.c_str(), path.c_str()) != 0)
    {
        remove(tmp.c_str());
        return false;
    }
    return true;
}

void EmulatorCore::SetRenderPeriod(int period)
{
    RenderPeriod = period < 1 ? 1 : period;
    if (!NDS) return;
    if (auto* r = dynamic_cast<SkipRenderer*>(&NDS->GPU.GetRenderer()))
        r->SetPeriod(RenderPeriod);
}

bool EmulatorCore::LastFrameDrawn() const
{
    if (!NDS) return false;
    auto* r = dynamic_cast<const SkipRenderer*>(&NDS->GPU.GetRenderer());
    return !r || r->LastFrameDrawn();
}

bool EmulatorCore::IsJITEnabled() const
{
    return NDS && NDS->IsJITEnabled();
}

bool EmulatorCore::SaveState(const std::string& path, std::string& error, bool background)
{
    if (!IsRunning())
    {
        error = "Aucun jeu en cours.";
        return false;
    }
    Savestate state;
    if (state.Error || !NDS->DoSavestate(&state) || state.Error)
    {
        error = "La sauvegarde d'état a échoué.";
        return false;
    }
    state.Finish();
    // One write at a time, in order.
    if (StateWriter.joinable()) StateWriter.join();
    if (background)
    {
        auto* bytes = static_cast<const u8*>(state.Buffer());
        std::vector<u8> data(bytes, bytes + state.Length());
        StateWriter = std::thread([path, data = std::move(data)]() {
            if (!WriteWholeFile(path, data.data(), data.size()))
                Platform::Log(Platform::LogLevel::Error, "Cannot write save state %s\n", path.c_str());
        });
        return true;
    }
    if (!WriteWholeFile(path, state.Buffer(), state.Length()))
    {
        error = "Impossible d'écrire le fichier de sauvegarde d'état.";
        return false;
    }
    return true;
}

bool EmulatorCore::LoadState(const std::string& path, std::string& error)
{
    // A state still being written in the background may be the one asked for.
    if (StateWriter.joinable()) StateWriter.join();
    if (!NDS || !NDS->GetNDSCart())
    {
        error = "Aucun jeu en cours.";
        return false;
    }
    std::vector<u8> data = ReadWholeFile(path);
    if (data.empty())
    {
        error = "Cet emplacement est vide.";
        return false;
    }

    // Keep the current console state, to roll back if the file is bad.
    auto backup = std::make_unique<Savestate>();
    if (backup->Error || !NDS->DoSavestate(backup.get()) || backup->Error)
    {
        error = "Mémoire insuffisante pour charger l'état.";
        return false;
    }
    backup->Finish();

    // The state carries its own copy of the game's save memory, which will
    // replace the save file: keep the current one as a backup.
    FlushSave(true);
    if (!SavePath.empty())
    {
        std::vector<u8> save = ReadWholeFile(SavePath);
        if (!save.empty()) WriteWholeFile(SavePath + ".bak", save.data(), save.size());
    }

    Savestate state(data.data(), (u32)data.size(), false);
    if (state.Error || !NDS->DoSavestate(&state) || state.Error)
    {
        Savestate restore(backup->Buffer(), backup->Length(), false);
        NDS->DoSavestate(&restore);
        error = "Ce fichier d'état est invalide ou vient d'une autre version.";
        return false;
    }
    // Rendering and the clock continue from the loaded state.
    Running = true;
    if (!NDS->IsRunning()) NDS->Start();
    return true;
}

// Far above what real codes do, far below what would slow the game down.
constexpr u64 MaxCheatWork = 0x100000;

CheatProblem CheckCheat(const std::vector<u32>& code)
{
    if (code.empty() || code.size() % 2) return CheatProblem::Incomplete;

    u64 work = 0;   // upper bound of the memory accesses made per frame
    u64 repeat = 1; // how many times the current line can run (loops)
    for (size_t i = 0; i < code.size(); i += 2)
    {
        u32 op = code[i] >> 24;
        u32 arg = code[i + 1];
        u64 cost = 1;
        switch (op >> 4)
        {
        case 0xC:
            if (op == 0xC0) repeat += arg;
            else if (op != 0xC5 && op != 0xC6) return CheatProblem::Unsupported;
            break;
        case 0xD:
            if (op > 0xDC) return CheatProblem::Unsupported;
            break;
        case 0xE: // followed by arg bytes of data, in whole lines
            {
                u64 dataWords = ((u64)arg + 7) / 8 * 2;
                if (dataWords > code.size() - (i + 2)) return CheatProblem::Incomplete;
                cost += dataWords * 2;
                i += dataWords;
            }
            break;
        case 0xF: // copies arg bytes
            cost += (u64)arg / 4 + 3;
            break;
        }
        // Checked at each line, so these can't overflow.
        work += repeat * cost;
        if (work > MaxCheatWork) return CheatProblem::TooHeavy;
        if (op == 0xD1 || op == 0xD2) repeat = 1;
    }
    return CheatProblem::None;
}

int EmulatorCore::SetCheats(const std::vector<std::vector<u32>>& codes)
{
    Cheats.clear();
    for (const auto& code : codes)
        if (CheckCheat(code) == CheatProblem::None) Cheats.push_back(code);
    ApplyCheats();
    return (int)Cheats.size();
}

void EmulatorCore::ApplyCheats()
{
    if (!NDS) return;
    std::vector<ARCode> list;
    for (const auto& code : Cheats)
        list.push_back(ARCode {nullptr, "", "", true, code});
    NDS->AREngine.Cheats = std::move(list);
}

void EmulatorCore::OnStop()
{
    Running = false;
}

void EmulatorCore::SetMultiplayerBackend(std::shared_ptr<MultiplayerBackend> backend)
{
    if (backend == Multiplayer) return;
    if (WifiOn && Multiplayer) Multiplayer->End();
    Multiplayer = std::move(backend);
    if (WifiOn && Multiplayer) Multiplayer->Begin();
}

}
