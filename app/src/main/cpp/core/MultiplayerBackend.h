/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.

    nds-emulator-android is free software: you can redistribute it and/or
    modify it under the terms of the GNU General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version. See the LICENSE file for details.
*/

#pragma once

#include "types.h"

namespace ndsemu
{

using melonDS::u8;
using melonDS::u16;
using melonDS::u64;

// Transport for melonDS "local multiplayer" (the emulated DS wireless link).
//
// melonDS exposes the DS local wireless as a set of MP_* platform callbacks.
// This interface mirrors them so that different transports can be plugged in
// without touching the emulator core:
//   - nothing (single player, the default)
//   - an internet relay with room codes (planned, step 3)
//   - Wi-Fi Direct between nearby phones (planned, step 4)
//
// All methods are called from the emulation thread. Implementations must not
// block for long: melonDS expects replies within the frame's time budget.
class MultiplayerBackend
{
public:
    virtual ~MultiplayerBackend() = default;

    virtual void Begin() = 0;
    virtual void End() = 0;

    virtual int SendPacket(u8* data, int len, u64 timestamp) = 0;
    virtual int RecvPacket(u8* data, u64* timestamp) = 0;
    virtual int SendCmd(u8* data, int len, u64 timestamp) = 0;
    virtual int SendReply(u8* data, int len, u64 timestamp, u16 aid) = 0;
    virtual int SendAck(u8* data, int len, u64 timestamp) = 0;
    virtual int RecvHostPacket(u8* data, u64* timestamp) = 0;
    virtual u16 RecvReplies(u8* data, u64 timestamp, u16 aidmask) = 0;

    // Total time (µs) the emulation spent waiting for the other consoles.
    virtual u64 WaitedMicros() { return 0; }
};

}
