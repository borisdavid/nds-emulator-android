/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

// Desktop smoke test for the native layer: builds a tiny homebrew ROM in
// memory (no commercial ROM or BIOS needed), boots it through EmulatorCore
// and checks that the picture, audio and save paths work.
//
// The ARM9 program powers the 2D engines, maps VRAM bank A to the LCD
// controller, switches the top screen to "VRAM display" mode and fills it
// with the color stored at ColorAddress (red), again and again. The ARM7
// program turns on the VBlank interrupt, which is when Action Replay codes run,
// then loops.

#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "EmulatorCore.h"
#include "PlatformPaths.h"

using namespace ndsemu;

namespace
{
const u32 Arm9Code[] = {
    0xE59F0038, 0xE59F1038, 0xE5801000, 0xE59F0034, 0xE3A01080, 0xE5C01000,
    0xE3A00301, 0xE3A01802, 0xE5801000, 0xE3A0051A, 0xE59F101C, 0xE3A02A06,
    0xE4801004, 0xE2522001, 0x1AFFFFFC, 0xEAFFFFF8, 0x04000304, 0x00008003,
    0x04000240, 0x001F001F,
};
const u32 ColorAddress = 0x0200004C; // last word of Arm9Code

const u32 Arm7Code[] = {
    0xE59F003C, // ldr r0, =0x04000000
    0xE3A01008, // mov r1, #8
    0xE1C010B4, // strh r1, [r0, #4]     DISPSTAT: VBlank interrupt
    0xE59F2034, // ldr r2, =0x0380FFFC   interrupt handler address
    0xE59F3034, // ldr r3, =handler
    0xE5823000, // str r3, [r2]
    0xE3A01001, // mov r1, #1
    0xE5801210, // str r1, [r0, #0x210]  IE: VBlank
    0xE5801208, // str r1, [r0, #0x208]  IME
    0xE321F01F, // msr cpsr_c, #0x1F     interrupts on
    0xEAFFFFFE, // b .
    // handler:
    0xE3A00301, // mov r0, #0x04000000
    0xE3A01001, // mov r1, #1
    0xE5801214, // str r1, [r0, #0x214]  IF: acknowledge
    0xE12FFF1E, // bx lr
    0x00000000,
    0x00000000,
    0x04000000, 0x0380FFFC, 0x0238002C,
};

void Put32(std::vector<u8>& rom, size_t offset, u32 value)
{
    memcpy(&rom[offset], &value, 4);
}

std::vector<u8> BuildTestRom()
{
    std::vector<u8> rom(0x20000, 0);
    memcpy(&rom[0x00], "SMOKETEST", 9);  // title
    memcpy(&rom[0x0C], "####", 4);       // game code (homebrew)
    memcpy(&rom[0x10], "00", 2);         // maker code

    // Outside the 0x4000-0x7FFF "secure area", which retail carts encrypt.
    const u32 arm9Offset = 0x8000, arm7Offset = 0xC000;
    Put32(rom, 0x20, arm9Offset);
    Put32(rom, 0x24, 0x02000000);
    Put32(rom, 0x28, 0x02000000);
    Put32(rom, 0x2C, sizeof(Arm9Code));
    Put32(rom, 0x30, arm7Offset);
    Put32(rom, 0x34, 0x02380000);
    Put32(rom, 0x38, 0x02380000);
    Put32(rom, 0x3C, sizeof(Arm7Code));
    Put32(rom, 0x80, (u32)rom.size()); // used ROM size
    Put32(rom, 0x84, 0x4000);          // header size

    memcpy(&rom[arm9Offset], Arm9Code, sizeof(Arm9Code));
    memcpy(&rom[arm7Offset], Arm7Code, sizeof(Arm7Code));
    return rom;
}

int failures = 0;

void Check(bool ok, const char* what)
{
    printf("[%s] %s\n", ok ? " OK " : "FAIL", what);
    if (!ok) failures++;
}
}

int main(int argc, char** argv)
{
    std::string tmpDir = argc > 1 ? argv[1] : "/tmp";
    SetDataDirectory(tmpDir);

    CoreConfig config;
    config.UseJIT = argc > 2 && std::string(argv[2]) == "jit";
    printf("JIT: %s\n", config.UseJIT ? "on" : "off");

    EmulatorCore core(config);

    std::string error;
    bool loaded = core.LoadROM(BuildTestRom(), "smoketest.nds", tmpDir + "/smoketest.sav", error);
    if (!loaded) printf("LoadROM error: %s\n", error.c_str());
    Check(loaded, "ROM loads and boots");
    if (!loaded) return 1;

    core.SetKeys((1u << Key_A) | (1u << Key_Start));
    core.Touch(128, 96);
    for (int i = 0; i < 120; i++) core.RunFrame();
    core.ReleaseTouch();
    core.SetKeys(0);
    Check(core.IsRunning(), "console still running after 120 frames");

    std::vector<u32> fb(FramebufferPixels);
    Check(core.CopyFramebuffer(fb.data()), "framebuffer available");

    u32 top = fb[ScreenWidth * 100 + 128];
    u32 r = (top >> 16) & 0xFF, g = (top >> 8) & 0xFF, b = top & 0xFF;
    printf("top screen pixel = 0x%08X\n", top);
    Check((top >> 24) == 0xFF && r >= 0xF0 && g == 0 && b == 0, "top screen is red (ARGB order is correct)");

    std::vector<s16> audio(4096 * 2);
    int frames = core.ReadAudio(audio.data(), 4096);
    printf("audio frames available: %d\n", frames);
    Check(frames > 0, "audio output is produced");

    // Save state round trip: the picture after loading must match the
    // picture right after saving.
    std::string statePath = tmpDir + "/smoketest.ml1";
    remove(statePath.c_str());
    Check(core.SaveState(statePath, error), "save state is written");
    if (!error.empty()) printf("SaveState error: %s\n", error.c_str());
    std::vector<u32> before(FramebufferPixels);
    core.RunFrame();
    core.CopyFramebuffer(before.data());
    for (int i = 0; i < 30; i++) core.RunFrame();
    error.clear();
    Check(core.LoadState(statePath, error), "save state is loaded");
    if (!error.empty()) printf("LoadState error: %s\n", error.c_str());
    core.RunFrame();
    std::vector<u32> after(FramebufferPixels);
    core.CopyFramebuffer(after.data());
    Check(before == after, "picture after loading the state matches");
    Check(core.IsRunning(), "console still running after loading a state");

    // A bad file must be refused without breaking the running game.
    std::string badPath = tmpDir + "/smoketest-bad.ml2";
    if (FILE* f = fopen(badPath.c_str(), "wb")) { fputs("not a state", f); fclose(f); }
    error.clear();
    Check(!core.LoadState(badPath, error) && !error.empty(), "invalid state file is refused");
    for (int i = 0; i < 10; i++) core.RunFrame();
    Check(core.IsRunning(), "console still running after a refused state");

    // Action Replay codes.
    auto topPixel = [&] {
        for (int i = 0; i < 5; i++) core.RunFrame();
        core.CopyFramebuffer(fb.data());
        return fb[ScreenWidth * 100 + 128] & 0xF0F0F0;
    };
    const u32 red = 0xF00000, green = 0x00F000, blue = 0x0000F0;
    const std::vector<u32> paintBlue = {ColorAddress, 0x7C007C00};
    // If the color is blue, make it green.
    const std::vector<u32> blueToGreen = {
        0x50000000 | ColorAddress, 0x7C007C00, ColorAddress, 0x03E003E0, 0xD2000000, 0};
    Check(core.SetCheats({blueToGreen}) == 1 && topPixel() == red, "conditional code waits for its condition");
    Check(core.SetCheats({paintBlue}) == 1 && topPixel() == blue, "code changes the game");
    Check(core.SetCheats({blueToGreen}) == 1 && topPixel() == green, "conditional code runs");
    Check(core.SetCheats({}) == 0 && core.IsRunning(), "codes can be removed");
    // The same through a loop and a data block.
    const std::vector<u32> loop = {
        0xD3000000, ColorAddress, 0xD5000000, 0x7C007C00, 0xC0000000, 1, 0xD7000000, 0, 0xD2000000, 0};
    Check(core.SetCheats({loop}) == 1 && topPixel() == blue, "code with a loop runs");
    Check(core.SetCheats({{0xE0000000 | ColorAddress, 4, 0x03E003E0, 0}}) == 1 && topPixel() == green,
          "code with a data block runs");

    Check(CheckCheat({}) == CheatProblem::Incomplete, "empty code is refused");
    Check(CheckCheat({ColorAddress}) == CheatProblem::Incomplete, "half a line is refused");
    Check(CheckCheat({0xE2000000, 0x10, 1, 2}) == CheatProblem::Incomplete, "truncated data block is refused");
    Check(CheckCheat({0xE2000000, 0xFFFFFFFF}) == CheatProblem::Incomplete, "huge data block is refused");
    Check(CheckCheat({0xC4000000, 0}) == CheatProblem::Unsupported, "unknown instruction is refused");
    Check(CheckCheat({0xC0000000, 0xFFFFFFFF, 0xD1000000, 0}) == CheatProblem::TooHeavy, "endless loop is refused");
    Check(CheckCheat({0xF2000000, 0xFFFFFFFF}) == CheatProblem::TooHeavy, "huge copy is refused");
    Check(core.SetCheats({{ColorAddress}, paintBlue}) == 1 && topPixel() == blue, "bad code doesn't stop the others");

    core.Reset();
    Check(topPixel() == blue, "codes stay on after a reset");
    core.SetCheats({});
    core.Reset();
    Check(topPixel() == red, "game is back to normal after a reset without codes");
    for (int i = 0; i < 10; i++) core.RunFrame();
    Check(core.IsRunning(), "reset works");

    // Fast-forward frame skipping: one frame in three drawn, no deadlock with
    // the threaded 3D renderer, the image is still right.
    core.SetRenderPeriod(3);
    int drawn = 0;
    for (int i = 0; i < 60; i++)
    {
        core.RunFrame();
        if (core.LastFrameDrawn()) drawn++;
    }
    printf("frames drawn at period 3: %d/60\n", drawn);
    Check(drawn >= 18 && drawn <= 22, "one frame in three is drawn while skipping");
    Check(topPixel() == red, "the shown image is still right while skipping");
    core.SetRenderPeriod(1);
    drawn = 0;
    for (int i = 0; i < 10; i++)
    {
        core.RunFrame();
        if (core.LastFrameDrawn()) drawn++;
    }
    Check(drawn >= 9, "every frame is drawn again at normal speed");

    // Save states taken while skipping (the automatic save does this) restart
    // the threaded 3D renderer: the next frame must be drawn, and skipping
    // must go on without hanging.
    core.SetRenderPeriod(3);
    std::string skipState = tmpDir + "/smoketest-skip.mst";
    bool afterStateDrawn = true;
    for (int i = 0; i < 30; i++)
    {
        if (i % 4 == 1)
        {
            core.SaveState(skipState, error);
            core.RunFrame();
            afterStateDrawn = afterStateDrawn && core.LastFrameDrawn();
        }
        else
        {
            core.RunFrame();
        }
    }
    Check(afterStateDrawn, "the frame after a save state is drawn while skipping");
    Check(core.LoadState(skipState, error), "a state saved while skipping loads");
    core.RunFrame();
    Check(core.LastFrameDrawn(), "the frame after loading a state is drawn");
    for (int i = 0; i < 30; i++) core.RunFrame();
    Check(topPixel() == red, "the image is still right after states while skipping");
    core.SetRenderPeriod(1);

    // Save state written in the background, then loaded back.
    std::string bgState = tmpDir + "/smoketest-bg.mst";
    Check(core.SaveState(bgState, error, true), "background save state starts");
    for (int i = 0; i < 5; i++) core.RunFrame();
    Check(core.LoadState(bgState, error), "background save state loads back");
    for (int i = 0; i < 5; i++) core.RunFrame();
    Check(core.IsRunning(), "console runs after loading it");

    printf("%s\n", failures ? "SMOKE TEST FAILED" : "SMOKE TEST PASSED");
    return failures ? 1 : 0;
}
