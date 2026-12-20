#include <cassert>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <vector>

extern "C" uint32_t flow_block_difference(const uint8_t*,size_t,const uint8_t*,size_t,size_t,size_t);

static void compare(size_t width,size_t height,size_t leftPitch,size_t rightPitch){
    std::vector<uint8_t> left((height-1)*leftPitch+width,0);
    std::vector<uint8_t> right((height-1)*rightPitch+width,255);
    assert(flow_block_difference(left.data(),leftPitch,right.data(),rightPitch,width,height)==255*width*height);
    assert(flow_block_difference(right.data(),rightPitch,right.data(),rightPitch,width,height)==0);
    uint32_t expected=0;
    for(size_t row=0;row<height;++row){
        for(size_t x=0;x<width;++x){
            auto& a=left.at(row*leftPitch+x);
            auto& b=right.at(row*rightPitch+x);
            a=uint8_t(31*x+97*row);
            b=uint8_t(157*x+11*row+23);
            expected+=uint32_t(std::abs(int(a)-int(b)));
        }
    }
    assert(flow_block_difference(left.data(),leftPitch,right.data(),rightPitch,width,height)==expected);
}

int main(){
    for(size_t width:{8U,16U,32U}){
        for(size_t height=1;height<=32;++height){
            compare(width,height,width,width);
            compare(width,height,width,width+17);
            compare(width,height,2*width,2*(width+7));
        }
    }
}
