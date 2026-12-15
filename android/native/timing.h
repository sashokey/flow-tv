#pragma once
#include <algorithm>
#include <cmath>
#include <numeric>
#include <cstdint>

struct Size {int w,h;};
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

inline Rate target(Rate src,Rate screen){
    if(src.n<=0||src.d<=0||screen.n<=0||screen.d<=0)return {};
    return 2*src.n*screen.d<=screen.n*src.d ? Rate{2*src.n,src.d} : Rate{};
}

inline Ns stamp(int64_t index,Rate r){
    int64_t ticks=index*r.d;
    return (ticks/r.n)*1000000000LL+((ticks%r.n)*1000000000LL+r.n/2)/r.n;
}
