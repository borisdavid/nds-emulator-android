/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

#pragma once

#include <atomic>

#include "GPU_Soft.h"

namespace ndsemu
{

/// melonDS's software renderer that can leave frames undrawn while
/// fast-forwarding: at ×3 only one frame in three reaches the screen, so the
/// other two need no 2D or 3D drawing (most of the work of a frame).
///
/// Drawing has no effect on the emulated console except display capture,
/// which writes to VRAM: as soon as a game uses it, every frame is drawn
/// again for a while. A frame is either fully drawn (2D and its 3D) or not at
/// all, so the threaded 3D renderer always gets as many requests as waits.
class SkipRenderer : public melonDS::SoftRenderer
{
public:
    explicit SkipRenderer(melonDS::NDS& nds) : SoftRenderer(nds) {}

    /// Draw one frame out of [period] (1 = all). Any thread.
    void SetPeriod(int period) { Period.store(period < 1 ? 1 : period, std::memory_order_relaxed); }
    /// Whether the frame that just ended was drawn (emulation thread).
    bool LastFrameDrawn() const { return LastDrawn; }

    void Reset() override;
    void PostSavestate() override;
    void Restart3DRendering() override;
    void DrawScanline(melonDS::u32 line) override;
    void DrawSprites(melonDS::u32 line) override;
    void Start3DRendering() override;
    void Finish3DRendering() override;
    void SwapBuffers() override;

private:
    std::atomic<int> Period {1};
    unsigned Counter = 0;
    // Frames left during which every frame is drawn (display capture seen).
    int DrawAllFrames = 0;
    // Whether the frame being drawn / the next one are drawn.
    bool DrawnThis = true;
    bool DrawnNext = true;
    // A 3D frame was started and must be waited for.
    bool Pending3D = true;
    bool Skipped3D = false;
    bool LastDrawn = true;
};

}
