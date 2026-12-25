/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

#include "SkipRenderer.h"

#include "GPU.h"

using namespace melonDS;

namespace ndsemu
{

namespace
{
// After a display capture, draw every frame for about a second.
constexpr int DrawAllAfterCapture = 60;
}

void SkipRenderer::Reset()
{
    SoftRenderer::Reset();
    Counter = 0;
    DrawAllFrames = 0;
    DrawnThis = DrawnNext = true;
    Pending3D = true;
    Skipped3D = false;
    LastDrawn = true;
}

// Saving or loading a state (the automatic save, a quick save, the backup
// taken before a load...) and restarting the 3D both make the threaded 3D
// renderer start a fresh image right away, for the next frame. That frame must
// then be drawn: otherwise the image's lines are never waited for, and from
// then on every drawn frame was shown before its 3D was finished (half-drawn
// images flickering at ×3, 0.12.0).
void SkipRenderer::PostSavestate()
{
    SoftRenderer::PostSavestate();
    DrawnThis = true;
    Pending3D = true;
}

void SkipRenderer::Restart3DRendering()
{
    SoftRenderer::Restart3DRendering();
    DrawnThis = true;
    Pending3D = true;
}

void SkipRenderer::DrawScanline(u32 line)
{
    if (GPU.CaptureEnable) DrawAllFrames = DrawAllAfterCapture;
    // Never draw only part of a frame: its 3D lines may not be rendered.
    if (DrawnThis) SoftRenderer::DrawScanline(line);
}

void SkipRenderer::DrawSprites(u32 line)
{
    // Line 0's sprites are prepared at the end of the previous frame.
    if (line == 0 ? DrawnNext : DrawnThis) SoftRenderer::DrawSprites(line);
}

void SkipRenderer::Start3DRendering()
{
    // Called during the vertical blank: the 3D image is for the next frame,
    // which is decided here.
    int period = Period.load(std::memory_order_relaxed);
    if (DrawAllFrames > 0) DrawAllFrames--;
    DrawnNext = period <= 1 || DrawAllFrames > 0 || (++Counter % (unsigned)period) == 0;

    if (DrawnNext)
    {
        // The previous 3D image is older than one frame: don't let the
        // renderer reuse it as "identical".
        if (Skipped3D) GPU.GPU3D.RenderFrameIdentical = false;
        SoftRenderer::Start3DRendering();
        Pending3D = true;
        Skipped3D = false;
    }
    else
    {
        Pending3D = false;
        Skipped3D = true;
    }
}

void SkipRenderer::Finish3DRendering()
{
    if (Pending3D) SoftRenderer::Finish3DRendering();
}

void SkipRenderer::SwapBuffers()
{
    // End of a frame. An undrawn frame keeps the last drawn image in front.
    LastDrawn = DrawnThis;
    if (DrawnThis) SoftRenderer::SwapBuffers();
    DrawnThis = DrawnNext;
}

}
