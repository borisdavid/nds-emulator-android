/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <functional>
#include <mutex>
#include <vector>

#include "MultiplayerBackend.h"

namespace ndsemu
{

// Online play: the emulated DS wireless link carried through a relay server
// (see server/ in the repository), where every player of a "room" sees the
// packets of the others, as if their consoles were next to each other.
//
// This class only does the DS side (queues, timeouts, who is connected). The
// actual network connection (a WebSocket, handled in Kotlin) is outside:
// outgoing messages go to the send function, incoming ones come in through
// OnMessage(). The logic follows melonDS's own LAN and LocalMP backends.
//
// Wire format, client -> server (server -> client: byte 1 is the sender id):
//   [1][target][kind][aid lo][aid hi][timestamp: 8 bytes LE][802.11 frame]
//        target 0xFF = everybody. kind 0 = regular frame, 1 = CMD (host),
//        2 = reply (client), 3 = ack (host)
//   [2][0xFF]   this console turned its wireless on
//   [3][0xFF]   this console turned its wireless off
//   [4][id]     (server only) a player left the room
class RelayBackend : public MultiplayerBackend
{
public:
    using SendFn = std::function<void(const u8* data, size_t len)>;

    enum MessageType : u8
    {
        Msg_Frame = 1,
        Msg_Begin = 2,
        Msg_End = 3,
        Msg_Left = 4,
    };
    static constexpr u8 Broadcast = 0xFF;
    static constexpr size_t FrameHeaderSize = 13;
    static constexpr int MaxPlayers = 16;

    explicit RelayBackend(SendFn send);

    // Thread-safe. Our player number in the room (0-15), given by the
    // server; -1 while not in a room (the console then plays alone).
    void SetLocalId(int id);
    // Thread-safe. How long the emulator may wait for the other consoles
    // (the network round trip must fit in it).
    void SetTimeoutMs(int ms);
    // Thread-safe. How long a received frame may wait in the queue before it
    // is considered part of an exchange that is already over.
    void SetStaleMs(int ms);
    // Counters for the diagnostics shown to the player (thread-safe).
    enum Stat
    {
        Stat_FramesOut,
        Stat_FramesIn,
        Stat_CmdsIn,
        Stat_RepliesIn,
        Stat_RepliesStale,
        Stat_ReplyTimeouts,  // host waited for a reply that never came
        Stat_HostTimeouts,   // client waited for the host that never came
        Stat_Dropped,        // frames that waited too long in the queue
        Stat_WaitMs,         // total time the emulation spent waiting for the others
        Stat_Count
    };
    void GetStats(int* out);
    // Thread-safe. A binary message from the server.
    void OnMessage(const u8* data, size_t len);
    // Thread-safe. Bit N set = player N has the DS wireless on.
    u16 GetConnectedMask();

    // Emulation thread (MultiplayerBackend).
    void Begin() override;
    void End() override;
    int SendPacket(u8* data, int len, u64 timestamp) override;
    int RecvPacket(u8* data, u64* timestamp) override;
    int SendCmd(u8* data, int len, u64 timestamp) override;
    int SendReply(u8* data, int len, u64 timestamp, u16 aid) override;
    int SendAck(u8* data, int len, u64 timestamp) override;
    int RecvHostPacket(u8* data, u64* timestamp) override;
    u16 RecvReplies(u8* data, u64 timestamp, u16 aidmask) override;
    u64 WaitedMicros() override;

private:
    using Clock = std::chrono::steady_clock;

    struct Packet
    {
        u8 Sender;
        u8 Kind;
        u16 Aid;
        u64 Timestamp;
        Clock::time_point Arrival;
        std::vector<u8> Data;
    };

    SendFn Send;

    std::mutex Lock;
    std::condition_variable Arrived;
    std::deque<Packet> Packets; // regular frames, CMDs and acks
    std::deque<Packet> Replies; // replies to our CMDs
    int MyId = -1;
    u16 Connected = 0;
    int LastHostId = -1;
    bool WifiOn = false;
    std::chrono::milliseconds Timeout {120};
    std::chrono::milliseconds StaleAfter {50};
    int Stats[Stat_Count] = {};
    // Time spent blocked in RecvReplies/RecvHostPacket (Stat_WaitMs).
    Clock::duration Waited {};
    // Bumped on every received message, so a waiting emulation thread can
    // spin on it without holding Lock.
    std::atomic<unsigned> Arrivals {0};

    int SendFrame(u8 kind, u16 aid, const u8* data, int len, u64 timestamp);
    void SendControl(u8 type);
    int RecvPacketGeneric(u8* data, bool block, u64* timestamp);
    void DropStale(Clock::time_point now);
    bool WaitForMessage(std::unique_lock<std::mutex>& guard, Clock::time_point deadline);
};

}
