#include "../native/handoff.h"
#include <cassert>
#include <chrono>
#include <future>
#include <latch>
#include <thread>
using namespace std::chrono_literals;

static void testRelease(bool enabled){
    Handoff pending;
    assert(pending.reserve(0ms));
    assert(pending.reserve(0ms));
    pending.consumed(true);
    assert(pending.reserve(0ms));
    assert(!pending.reserve(0ms));
    std::latch started(1);
    auto producer=std::async(std::launch::async,[&]{
        started.count_down();
        return pending.reserve(3s);
    });
    started.wait();
    assert(producer.wait_for(10ms)==std::future_status::timeout);
    pending.consumed(enabled);
    assert(producer.wait_for(1s)==std::future_status::ready);
    assert(producer.get());
    assert(pending.reserve(0ms)==!enabled);
    pending.consumed(false);
    assert(pending.reserve(0ms));
}

int main(){
    testRelease(false);
    testRelease(true);
}
