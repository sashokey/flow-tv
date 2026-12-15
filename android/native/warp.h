#pragma once
#include "timing.h"
#include <vector>
#include <array>
#include <span>
#include <limits>

template<class T> std::span<T> foreignBuffer(T* address,size_t length){
    if(!address || length>SIZE_MAX/sizeof(T))return {};
#pragma clang unsafe_buffer_usage begin
    return std::span<T>(address,length);
#pragma clang unsafe_buffer_usage end
}
struct GpuParams {
    int algorithm,width,height,cx,cy,pel,blockW,blockH,originX,originY,phase,sad,linear,cubic,ref,offsetX,offsetY;
    float blend;
    int dither;
};
struct Warp {
    Size grid{},block{},origin{};
    int algorithm=0,phase=0;
    float blend=0;
    std::vector<float> xy,extended;
    std::vector<uint8_t> coverage;
    bool usable() const {
        return algorithm==23 && phase==128 && grid.w>0 && grid.h>0 && block.w>0 && block.h>0
                && grid.w<=4096 && grid.h<=4096
                && xy.size()==size_t(grid.w)*size_t(grid.h)*4 && extended.size()==xy.size()
                && coverage.size()==size_t(grid.w)*size_t(grid.h)*2;
    }
    static void receive(void* handle,const GpuParams* p,const int* grid,const int16_t* data,const uint8_t* masks){
        if(!handle||!p||!grid||!data||!masks||p->pel!=2)return;
        auto dimensions=foreignBuffer(grid,2);
        for(int size:dimensions)if(size<=0||size>4096)return;
        for(int value:{p->blockW,p->blockH,p->originX,p->originY}){
            if(value<std::numeric_limits<int>::min()/2||value>std::numeric_limits<int>::max()/2)return;
        }
        auto& self=*static_cast<Warp*>(handle);
        self.grid={dimensions[0],dimensions[1]};self.block={2*p->blockW,2*p->blockH};
        self.origin={2*p->originX,2*p->originY};
        self.algorithm=p->algorithm;self.phase=p->phase;self.blend=p->blend;
        size_t n=size_t(dimensions[0])*size_t(dimensions[1]);
        auto vectors=foreignBuffer(data,8*n);
        auto cover=foreignBuffer(masks,2*n);
        self.xy.resize(n*4);
        self.extended.resize(n*4);
        self.coverage.assign(cover.begin(),cover.end());
        for(size_t i=0;i<n;++i)for(size_t c=0;c<4;++c){
            self.xy[4*i+c]=vectors[8*i+c];
            self.extended[4*i+c]=vectors[8*i+4+c];
        }
    }
};
