/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

#include "RelayBackend.h"

#include <algorithm>
#include <cstring>
#include <thread>

namespace ndsemu
{

namespace
{
// Largest 802.11 frame melonDS hands over (its TX/RX buffers are 2 KiB).
constexpr int MaxFrameSize = 2048;
// Each client reply has a 1 KiB slot in melonDS's reply buffer.
constexpr int MaxReplySize = 1024;
// Keeps a flood (or a paused emulator) from eating memory.
constexpr size_t MaxQueued = 256;
// Before sleeping until a message arrives, the emulation thread checks for it
// in a loop for this long: waking a sleeping thread (and its CPU core) costs
// up to a millisecond or more on a phone, once per message, on both phones.
// Kept short: a long spin keeps a CPU core busy for nothing, and over a long
// party the phone heats up and slows down.
constexpr auto SpinTime = std::chrono::microseconds(500);

void Put64(u8* dst, u64 v)
{
    for (int i = 0; i < 8; i++) dst[i] = (u8)(v >> (8 * i));
}

u64 Get64(const u8* src)
{
    u64 v = 0;
    for (int i = 0; i < 8; i++) v |= (u64)src[i] << (8 * i);
    return v;
}
}

RelayBackend::RelayBackend(SendFn send) : Send(std::move(send))
{
}

void RelayBackend::SetLocalId(int id)
{
    bool announce;
    {
        std::lock_guard<std::mutex> guard(Lock);
        MyId = (id >= 0 && id < MaxPlayers) ? id : -1;
        Connected = (MyId >= 0 && WifiOn) ? (u16)(1 << MyId) : 0;
        LastHostId = -1;
        Packets.clear();
        Replies.clear();
        announce = MyId >= 0 && WifiOn;
    }
    // Joined a room while the game already had its wireless on.
    if (announce) SendControl(Msg_Begin);
    Arrivals.fetch_add(1, std::memory_order_release);
    Arrived.notify_all();
}

void RelayBackend::SetTimeoutMs(int ms)
{
    std::lock_guard<std::mutex> guard(Lock);
    Timeout = std::chrono::milliseconds(ms < 10 ? 10 : (ms > 1000 ? 1000 : ms));
}

void RelayBackend::SetStaleMs(int ms)
{
    std::lock_guard<std::mutex> guard(Lock);
    StaleAfter = std::chrono::milliseconds(ms < 5 ? 5 : (ms > 500 ? 500 : ms));
}

u64 RelayBackend::WaitedMicros()
{
    std::lock_guard<std::mutex> guard(Lock);
    return (u64)std::chrono::duration_cast<std::chrono::microseconds>(Waited).count();
}

void RelayBackend::GetStats(int* out)
{
    std::lock_guard<std::mutex> guard(Lock);
    Stats[Stat_WaitMs] = (int)std::chrono::duration_cast<std::chrono::milliseconds>(Waited).count();
    for (int i = 0; i < Stat_Count; i++) out[i] = Stats[i];
}

u16 RelayBackend::GetConnectedMask()
{
    std::lock_guard<std::mutex> guard(Lock);
    return Connected;
}

void RelayBackend::OnMessage(const u8* data, size_t len)
{
    if (len < 2) return;
    u8 type = data[0];
    u8 sender = data[1];
    if (sender >= MaxPlayers) return;

    {
        std::lock_guard<std::mutex> guard(Lock);
        if (MyId < 0 || sender == MyId) return;

        switch (type)
        {
        case Msg_Frame:
        {
            if (len < FrameHeaderSize) return;
            size_t payload = len - FrameHeaderSize;
            if (payload > MaxFrameSize) return;

            Packet p;
            p.Sender = sender;
            p.Kind = data[2];
            p.Aid = (u16)(data[3] | (data[4] << 8));
            p.Timestamp = Get64(&data[5]);
            p.Arrival = Clock::now();
            p.Data.assign(data + FrameHeaderSize, data + len);

            Stats[Stat_FramesIn]++;
            if (p.Kind == 1) Stats[Stat_CmdsIn]++;
            if (p.Kind == 2) Stats[Stat_RepliesIn]++;
            auto& queue = (p.Kind == 2) ? Replies : Packets;
            if (queue.size() >= MaxQueued) queue.pop_front();
            queue.push_back(std::move(p));
            break;
        }
        case Msg_Begin:
            Connected |= (u16)(1 << sender);
            break;
        case Msg_End:
        case Msg_Left:
            Connected &= (u16)~(1 << sender);
            break;
        default:
            return;
        }
    }
    Arrivals.fetch_add(1, std::memory_order_release);
    Arrived.notify_all();
}

bool RelayBackend::WaitForMessage(std::unique_lock<std::mutex>& guard, Clock::time_point deadline)
{
    // Returns false once the deadline has passed with nothing new.
    auto before = Clock::now();
    unsigned seen = Arrivals.load(std::memory_order_acquire);
    bool arrived = false;
    guard.unlock();
    auto spinEnd = std::min(deadline, before + SpinTime);
    while (Clock::now() < spinEnd)
    {
        if (Arrivals.load(std::memory_order_acquire) != seen)
        {
            arrived = true;
            break;
        }
        std::this_thread::yield();
    }
    guard.lock();
    if (!arrived && Arrivals.load(std::memory_order_acquire) == seen)
        arrived = Arrived.wait_until(guard, deadline) == std::cv_status::no_timeout;
    else
        arrived = true;
    Waited += Clock::now() - before;
    return arrived || Clock::now() < deadline;
}

void RelayBackend::SendControl(u8 type)
{
    u8 msg[2] = {type, Broadcast};
    Send(msg, sizeof(msg));
}

int RelayBackend::SendFrame(u8 kind, u16 aid, const u8* data, int len, u64 timestamp)
{
    if (len < 0 || len > MaxFrameSize) return 0;

    u8 target;
    {
        std::lock_guard<std::mutex> guard(Lock);
        if (MyId < 0) return 0;
        // Replies only matter to the console that sent the CMD.
        target = (kind == 2 && LastHostId >= 0) ? (u8)LastHostId : Broadcast;
        Stats[Stat_FramesOut]++;
    }

    std::vector<u8> msg(FrameHeaderSize + len);
    msg[0] = Msg_Frame;
    msg[1] = target;
    msg[2] = kind;
    msg[3] = (u8)(aid & 0xFF);
    msg[4] = (u8)(aid >> 8);
    Put64(&msg[5], timestamp);
    if (len) memcpy(&msg[FrameHeaderSize], data, len);
    Send(msg.data(), msg.size());
    return len;
}

void RelayBackend::DropStale(Clock::time_point now)
{
    while (!Packets.empty() && now - Packets.front().Arrival > StaleAfter)
    {
        Packets.pop_front();
        Stats[Stat_Dropped]++;
    }
}

int RelayBackend::RecvPacketGeneric(u8* data, bool block, u64* timestamp)
{
    std::unique_lock<std::mutex> guard(Lock);
    if (MyId < 0) return 0;

    auto deadline = Clock::now() + Timeout;
    for (;;)
    {
        DropStale(Clock::now());
        if (!Packets.empty()) break;
        if (!block) return 0;
        if (!WaitForMessage(guard, deadline))
        {
            DropStale(Clock::now());
            if (Packets.empty())
            {
                Stats[Stat_HostTimeouts]++;
                return 0;
            }
            break;
        }
        if (MyId < 0) return 0;
    }

    Packet p = std::move(Packets.front());
    Packets.pop_front();

    if (p.Kind == 1) LastHostId = p.Sender;
    if (!p.Data.empty()) memcpy(data, p.Data.data(), p.Data.size());
    if (timestamp) *timestamp = p.Timestamp;
    return (int)p.Data.size();
}

void RelayBackend::Begin()
{
    bool send;
    {
        std::lock_guard<std::mutex> guard(Lock);
        WifiOn = true;
        LastHostId = -1;
        send = MyId >= 0;
        if (send) Connected |= (u16)(1 << MyId);
    }
    if (send) SendControl(Msg_Begin);
}

void RelayBackend::End()
{
    bool send;
    {
        std::lock_guard<std::mutex> guard(Lock);
        WifiOn = false;
        send = MyId >= 0;
        if (send) Connected &= (u16)~(1 << MyId);
    }
    if (send) SendControl(Msg_End);
}

int RelayBackend::SendPacket(u8* data, int len, u64 timestamp)
{
    return SendFrame(0, 0, data, len, timestamp);
}

int RelayBackend::RecvPacket(u8* data, u64* timestamp)
{
    return RecvPacketGeneric(data, false, timestamp);
}

int RelayBackend::SendCmd(u8* data, int len, u64 timestamp)
{
    {
        // A new exchange: older replies are of no use anymore.
        std::lock_guard<std::mutex> guard(Lock);
        Replies.clear();
    }
    return SendFrame(1, 0, data, len, timestamp);
}

int RelayBackend::SendReply(u8* data, int len, u64 timestamp, u16 aid)
{
    return SendFrame(2, aid, data, len, timestamp);
}

int RelayBackend::SendAck(u8* data, int len, u64 timestamp)
{
    return SendFrame(3, 0, data, len, timestamp);
}

int RelayBackend::RecvHostPacket(u8* data, u64* timestamp)
{
    {
        std::lock_guard<std::mutex> guard(Lock);
        // The host left: tell the game the connection is lost.
        if (LastHostId != -1 && !(Connected & (1 << LastHostId))) return -1;
    }
    return RecvPacketGeneric(data, true, timestamp);
}

u16 RelayBackend::RecvReplies(u8* data, u64 timestamp, u16 aidmask)
{
    std::unique_lock<std::mutex> guard(Lock);
    if (MyId < 0) return 0;

    u16 ret = 0;
    u16 replied = (u16)(1 << MyId);
    // Nobody else is listening: no reply will come.
    if ((replied & Connected) == Connected) return 0;

    auto deadline = Clock::now() + Timeout;
    for (;;)
    {
        while (Replies.empty())
        {
            if (!WaitForMessage(guard, deadline) && Replies.empty())
            {
                Stats[Stat_ReplyTimeouts]++;
                return ret;
            }
            if (MyId < 0) return ret;
            // Someone left while we waited.
            if (((replied & Connected) == Connected) && Replies.empty()) return ret;
        }

        Packet p = std::move(Replies.front());
        Replies.pop_front();

        // Stale: a reply to an earlier CMD.
        if (timestamp >= 32 && p.Timestamp < timestamp - 32)
        {
            Stats[Stat_RepliesStale]++;
            continue;
        }

        u16 aid = p.Aid;
        if (!p.Data.empty() && aid >= 1 && aid <= 15)
        {
            size_t len = p.Data.size() > MaxReplySize ? MaxReplySize : p.Data.size();
            memcpy(&data[(aid - 1) * MaxReplySize], p.Data.data(), len);
            ret |= (u16)(1 << aid);
        }

        replied |= (u16)(1 << p.Sender);
        if (((replied & Connected) == Connected) || ((ret & aidmask) == aidmask))
            return ret;
    }
}

}
