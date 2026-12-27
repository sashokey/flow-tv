#pragma once
#include <algorithm>
#include <cmath>
#include <numeric>
#include <cstdint>

struct Size {int w,h;};
inline Size motionSize(Size size){
    constexpr int maxEdge=480;
    if(size.w<64||size.h<64)return {};
    const double scale=std::min(0.5,double(maxEdge)/std::max(size.w,size.h));
    const int width=std::max(32,8*int(std::lround(size.w*scale/8)));
    const int height=std::max(32,4*int(std::lround(size.h*scale/4)));
    return {width,height};
}
struct Rate {
    int64_t n=0,d=1;
    double fps() const {return double(n)/double(d);}
};

inline Size fit(int w,int h,int sw,int sh){
    if(std::min({w,h,sw,sh})<2) return {};
    double k=std::min({1.,double(sw)/w,double(sh)/h});
    return {int(w*k+1e-6)&~1,int(h*k+1e-6)&~1};
}
inline Rate rate(double v){
    if(!std::isfinite(v)||v<1||v>480) return {0,1};
    for(int n:{12000,15000,24000,30000,48000,60000,120000})
        if(std::abs(v-n/1001.)<0.0002) return {n,1001};
    int a=static_cast<int>(std::lround(v*1000)),g=std::gcd(a,1000);
    return {a/g,1000/g};
}
using Ns=int64_t;

inline Rate displayRate(double hz){
    constexpr double tolerance=0.005;
    for(auto mode:{Rate{50,1},Rate{60000,1001},Rate{60,1}}){
        if(std::abs(hz-mode.fps())<tolerance)return mode;
    }
    return rate(hz);
}

inline Rate target(Rate src,Rate screen){
    if(src.n<=0||src.d<=0||screen.n<=0||screen.d<=0)return {};
    return 2*src.n*screen.d<=screen.n*src.d ? Rate{2*src.n,src.d} : Rate{};
}

inline Ns stamp(int64_t index,Rate r){
    int64_t ticks=index*r.d;
    return (ticks/r.n)*1000000000LL+((ticks%r.n)*1000000000LL+r.n/2)/r.n;
}

class SwapTiming {
    Ns requested=0;
    Ns delay=0;
    Ns completed=0;
public:
    void reset(){requested=delay=completed=0;}
    void complete(Ns time){completed=time;}
    Ns postponement()const{return delay;}
    Ns deadline()const{return requested+delay;}
    Ns schedule(Ns targetTime,Ns ready,Ns period){
        if(targetTime<=0||period<=0||targetTime>INT64_MAX-period){
            reset();
            return targetTime;
        }
        if(targetTime<=requested)reset();
        const Ns spare=std::max<Ns>(0,targetTime-requested-period);
        const auto shortfall=[period](Ns margin){
            return period-std::clamp<Ns>(margin,0,period);
        };
        const Ns previous=completed?std::max(delay,shortfall(requested-completed)):delay;
        delay=std::max(previous-spare,shortfall(targetTime-ready));
        requested=targetTime;
        completed=0;
        return deadline();
    }
};
