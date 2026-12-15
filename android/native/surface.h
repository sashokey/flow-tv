#pragma once
#include <mutex>
#include <optional>
#include <utility>

template<class Window> class SurfaceGate {
    std::mutex guard;
    int selected=0;
    std::optional<Window> surface;
public:
    void select(int key){
        std::lock_guard lock(guard);
        surface.reset();
        selected=key;
    }
    template<class... Args> bool attach(int key,Args&&... args){
        std::lock_guard lock(guard);
        if(!key||key!=selected||surface)return false;
        surface.emplace(std::forward<Args>(args)...);
        return true;
    }
    template<class Draw> bool draw(int key,Draw drawFrame){
        std::lock_guard lock(guard);
        if(!surface||key!=selected)return false;
        drawFrame(*surface);
        return true;
    }
    void detach(int key){
        std::lock_guard lock(guard);
        if(selected!=key)return;
        selected=0;
        surface.reset();
    }
};
