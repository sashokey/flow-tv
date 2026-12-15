#include <cassert>
#include <atomic>
#include <chrono>
#include <future>
#include "../native/surface.h"

using namespace std::chrono_literals;

struct Window {
    std::atomic<int>& releaseCount;
    explicit Window(std::atomic<int>& count):releaseCount(count){}
    ~Window(){++releaseCount;}
};

int main(){
    std::atomic<int> releases=0;
    SurfaceGate<Window> gate;
    gate.select(1);
    assert(gate.attach(1,releases));
    std::promise<void> drawing,allowSwap,teardown,network;
    auto worker=std::async(std::launch::async,[&]{
        assert(gate.draw(1,[&](Window&){
            drawing.set_value();
            allowSwap.get_future().wait();
            assert(releases==0);
        }));
        network.get_future().wait();
        assert(!gate.draw(1,[](Window&){assert(false);}));
        gate.detach(1);
    });
    drawing.get_future().wait();
    auto ui=std::async(std::launch::async,[&]{teardown.set_value();gate.detach(1);});
    teardown.get_future().wait();
    assert(ui.wait_for(20ms)==std::future_status::timeout);
    allowSwap.set_value();
    assert(ui.wait_for(1s)==std::future_status::ready);
    assert(releases==1);
    assert(!gate.attach(1,releases));
    gate.select(2);
    assert(gate.attach(2,releases));
    network.set_value();
    worker.get();
    assert(gate.draw(2,[](Window&){}));
    gate.detach(2);
    assert(releases==2);
}
