/*
    Copyright 2026 nds-emulator-android contributors

    This file is part of nds-emulator-android, a frontend for melonDS.
    Licensed under the GNU General Public License v3 or later; see LICENSE.
*/

// Desktop test for RelayBackend: several backends talk through an in-process
// fake relay server (same routing rules as server/src/index.js, with an
// optional network delay), and play a host/client exchange the way melonDS's
// wireless emulation does: CMD from the host, reply from each client, ack.

#include <atomic>
#include <condition_variable>
#include <cstdio>
#include <deque>
#include <mutex>
#include <cstring>
#include <memory>
#include <thread>
#include <vector>

#include "RelayBackend.h"

using namespace ndsemu;
using namespace std::chrono;

namespace
{
int Failures = 0;

#define CHECK(cond) do { if (!(cond)) { std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); Failures++; } } while (0)

// Routes messages like the real server: rewrites byte 1 to the sender id and
// forwards to the target, or to everybody else.
class FakeRelay
{
public:
    explicit FakeRelay(milliseconds delay) : Delay(delay)
    {
        if (Delay.count()) Courier = std::thread(&FakeRelay::Deliver, this);
    }

    ~FakeRelay()
    {
        {
            std::lock_guard<std::mutex> guard(Lock);
            Quit = true;
        }
        Wake.notify_all();
        if (Courier.joinable()) Courier.join();
    }

    std::shared_ptr<RelayBackend> Join()
    {
        int id = (int)Players.size();
        auto backend = std::make_shared<RelayBackend>([this, id](const u8* data, size_t len) {
            Route(id, std::vector<u8>(data, data + len));
        });
        Players.push_back(backend);
        backend->SetLocalId(id);
        return backend;
    }

    void Leave(int id)
    {
        u8 msg[2] = {RelayBackend::Msg_Left, (u8)id};
        for (size_t i = 0; i < Players.size(); i++)
            if ((int)i != id) Players[i]->OnMessage(msg, 2);
    }

private:
    milliseconds Delay;
    std::vector<std::shared_ptr<RelayBackend>> Players;

    // Delayed delivery that keeps the order of messages, like a TCP stream.
    struct InFlight
    {
        steady_clock::time_point Due;
        std::shared_ptr<RelayBackend> Dst;
        std::vector<u8> Msg;
    };
    std::mutex Lock;
    std::condition_variable Wake;
    std::deque<InFlight> Queue;
    bool Quit = false;
    std::thread Courier;

    void Deliver()
    {
        std::unique_lock<std::mutex> guard(Lock);
        for (;;)
        {
            if (Quit) return;
            if (Queue.empty()) { Wake.wait(guard); continue; }
            if (steady_clock::now() < Queue.front().Due) { Wake.wait_until(guard, Queue.front().Due); continue; }
            InFlight f = std::move(Queue.front());
            Queue.pop_front();
            guard.unlock();
            f.Dst->OnMessage(f.Msg.data(), f.Msg.size());
            guard.lock();
        }
    }

    void Route(int sender, std::vector<u8> msg)
    {
        u8 target = msg[1];
        msg[1] = (u8)sender;
        for (size_t i = 0; i < Players.size(); i++)
        {
            if ((int)i == sender) continue;
            if (target != RelayBackend::Broadcast && target != i) continue;
            auto dst = Players[i];
            if (Delay.count() == 0)
            {
                dst->OnMessage(msg.data(), msg.size());
            }
            else
            {
                {
                    std::lock_guard<std::mutex> guard(Lock);
                    Queue.push_back({steady_clock::now() + Delay, dst, msg});
                }
                Wake.notify_all();
            }
        }
    }
};

// One full exchange per round: the host sends a CMD, each client receives it
// and answers with its own reply, the host collects the replies and acks.
void RunExchanges(milliseconds delay, int rounds)
{
    FakeRelay relay(delay);
    auto host = relay.Join();
    auto client1 = relay.Join();
    auto client2 = relay.Join();
    for (auto& b : {host, client1, client2}) b->SetTimeoutMs(200);

    host->Begin();
    client1->Begin();
    client2->Begin();
    std::this_thread::sleep_for(delay * 2 + milliseconds(5));
    CHECK(host->GetConnectedMask() == 0x7);
    CHECK(client1->GetConnectedMask() == 0x7);

    std::atomic<int> clientOk{0};
    auto clientLoop = [&](std::shared_ptr<RelayBackend> me, u16 aid) {
        u8 buf[2048];
        for (int r = 0; r < rounds; r++)
        {
            u64 ts = 0;
            int len = me->RecvHostPacket(buf, &ts);
            if (len != 4 || buf[0] != 0xC0 || buf[1] != (u8)r) continue;
            u8 reply[3] = {0xEE, (u8)aid, (u8)r};
            me->SendReply(reply, 3, ts + 10, aid);
            // the ack
            len = me->RecvHostPacket(buf, &ts);
            if (len == 1 && buf[0] == 0xAC) clientOk++;
        }
    };
    std::thread t1(clientLoop, client1, 1);
    std::thread t2(clientLoop, client2, 2);

    int hostOk = 0;
    std::vector<u8> replies(15 * 1024);
    for (int r = 0; r < rounds; r++)
    {
        u64 ts = 1000 + r * 100;
        u8 cmd[4] = {0xC0, (u8)r, 0, 0};
        host->SendCmd(cmd, 4, ts);
        u16 got = host->RecvReplies(replies.data(), ts, 0x6);
        if (got == 0x6 && replies[0] == 0xEE && replies[1] == 1 && replies[2] == (u8)r &&
            replies[1024] == 0xEE && replies[1025] == 2 && replies[1026] == (u8)r)
            hostOk++;
        u8 ack = 0xAC;
        host->SendAck(&ack, 1, ts + 50);
    }
    t1.join();
    t2.join();

    std::printf("delay %d ms: host got all replies in %d/%d rounds, clients got %d/%d acks\n",
                (int)delay.count(), hostOk, rounds, clientOk.load(), rounds * 2);
    CHECK(hostOk == rounds);
    CHECK(clientOk == rounds * 2);
}

void TestNotInRoom()
{
    auto alone = std::make_shared<RelayBackend>([](const u8*, size_t) { CHECK(!"must not send"); });
    u8 buf[2048];
    u64 ts;
    alone->Begin();
    CHECK(alone->SendPacket(buf, 10, 0) == 0);
    CHECK(alone->RecvPacket(buf, &ts) == 0);
    CHECK(alone->RecvHostPacket(buf, &ts) == 0);
    CHECK(alone->RecvReplies(buf, 0, 0xFFFE) == 0);
    std::printf("not in a room: ok\n");
}

void TestHostLeaves()
{
    FakeRelay relay(milliseconds(0));
    auto host = relay.Join();
    auto client = relay.Join();
    client->SetTimeoutMs(50);
    host->Begin();
    client->Begin();

    u8 cmd[2] = {1, 2};
    host->SendCmd(cmd, 2, 100);
    u8 buf[2048];
    u64 ts;
    CHECK(client->RecvHostPacket(buf, &ts) == 2);
    relay.Leave(0);
    CHECK(client->RecvHostPacket(buf, &ts) == -1);
    CHECK(client->GetConnectedMask() == 0x2);

    // A host with nobody left gets no replies, without waiting.
    auto start = steady_clock::now();
    CHECK(client->RecvReplies(buf, 0, 0x2) == 0);
    CHECK(steady_clock::now() - start < milliseconds(10));
    std::printf("host leaving: ok\n");
}

void TestLateJoin()
{
    // The game turned its wireless on before joining the room.
    std::vector<std::vector<u8>> sent;
    auto backend = std::make_shared<RelayBackend>([&](const u8* d, size_t n) { sent.emplace_back(d, d + n); });
    backend->Begin();
    CHECK(sent.empty());
    backend->SetLocalId(3);
    CHECK(sent.size() == 1 && sent[0][0] == RelayBackend::Msg_Begin);
    CHECK(backend->GetConnectedMask() == (1 << 3));
    std::printf("late join: ok\n");
}

void TestTimeout()
{
    FakeRelay relay(milliseconds(0));
    auto host = relay.Join();
    auto client = relay.Join();
    host->SetTimeoutMs(40);
    host->Begin();
    client->Begin();
    u8 buf[15 * 1024];
    auto start = steady_clock::now();
    CHECK(host->RecvReplies(buf, 0, 0x2) == 0);
    auto waited = duration_cast<milliseconds>(steady_clock::now() - start).count();
    CHECK(waited >= 35 && waited < 200);
    std::printf("timeout without reply: waited %d ms\n", (int)waited);
}
}

int main()
{
    TestNotInRoom();
    TestLateJoin();
    TestHostLeaves();
    TestTimeout();
    RunExchanges(milliseconds(0), 300);
    RunExchanges(milliseconds(30), 30);

    if (Failures)
    {
        std::printf("%d check(s) failed\n", Failures);
        return 1;
    }
    std::printf("all relay tests passed\n");
    return 0;
}
