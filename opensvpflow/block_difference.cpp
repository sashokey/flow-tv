#include "../android/native/foreign.h"
#include <arm_neon.h>

extern "C" uint32_t flow_block_difference(const uint8_t* left,size_t leftPitch,
        const uint8_t* right,size_t rightPitch,size_t width,size_t height);

static uint32_t total(uint16x8_t lanes){
    const auto halves=vpaddlq_u32(vpaddlq_u16(lanes));
    return uint32_t(vgetq_lane_u64(halves,0)+vgetq_lane_u64(halves,1));
}

extern "C" uint32_t flow_block_difference(const uint8_t* left,size_t leftPitch,
        const uint8_t* right,size_t rightPitch,size_t width,size_t height){
    const auto a=foreignBuffer(left,(height-1)*leftPitch+width);
    const auto b=foreignBuffer(right,(height-1)*rightPitch+width);
    auto first=vdupq_n_u16(0);
    if(width==8){
        for(size_t row=0;row<height;++row){
            const auto x=vld1_u8(a.subspan(row*leftPitch,8).data());
            const auto y=vld1_u8(b.subspan(row*rightPitch,8).data());
            first=vabal_u8(first,x,y);
        }
        return total(first);
    }
    auto second=vdupq_n_u16(0);
    for(size_t row=0;row<height;++row){
        const auto x=a.subspan(row*leftPitch,width);
        const auto y=b.subspan(row*rightPitch,width);
        first=vpadalq_u8(first,vabdq_u8(vld1q_u8(x.data()),vld1q_u8(y.data())));
        if(width==32){
            const auto highX=vld1q_u8(x.subspan(16).data());
            const auto highY=vld1q_u8(y.subspan(16).data());
            second=vpadalq_u8(second,vabdq_u8(highX,highY));
        }
    }
    return total(vaddq_u16(first,second));
}
