#pragma once
#include "timing.h"
#include <vector>
#include <array>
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
                && xy.size()==size_t(grid.w)*grid.h*4 && extended.size()==xy.size()
                && coverage.size()==size_t(grid.w)*grid.h*2;
    }
    static void receive(void* handle,const GpuParams* p,const int* grid,const int16_t* data,const uint8_t* masks){
        auto& self=*static_cast<Warp*>(handle);
        if(!p||!grid||!data||!masks||grid[0]<=0||grid[1]<=0||grid[0]>4096||grid[1]>4096||p->pel!=2)return;
        self.grid={grid[0],grid[1]};self.block={2*p->blockW,2*p->blockH};
        self.origin={2*p->originX,2*p->originY};
        self.algorithm=p->algorithm;self.phase=p->phase;self.blend=p->blend;
        int n=grid[0]*grid[1];
        self.xy.resize(n*4);
        self.extended.resize(n*4);
        self.coverage.assign(masks,masks+2*n);
        for(int i=0;i<n;++i)for(int c=0;c<4;++c){
            self.xy[4*i+c]=data[8*i+c]*(2.f/p->pel);
            self.extended[4*i+c]=data[8*i+4+c]*(2.f/p->pel);
        }
    }
};
