#pragma once
#include <chrono>
#include <condition_variable>
#include <mutex>

class Handoff {
    std::mutex guard;
    std::condition_variable changed;
    bool enabled=false;
    bool pending=false;
public:
    bool reserve(std::chrono::milliseconds timeout){
        std::unique_lock lock(guard);
        if(!enabled)return true;
        const bool available=!pending||changed.wait_for(lock,timeout,[this]{return !pending;});
        pending=enabled;
        return available;
    }
    void consumed(bool active){
        std::lock_guard lock(guard);
        enabled=active;
        if(!pending)return;
        pending=false;
        changed.notify_one();
    }
};

extern "C" void flow_frame_consumed(bool active);
