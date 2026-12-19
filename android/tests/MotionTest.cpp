#include "../native/flow.h"
#include <chrono>
#include <cstdio>

static Image movingFrame(int offset){
    constexpr Size size{480,272};
    auto image=std::make_shared<Pixels>(size);
    std::fill(image->data.begin(),image->data.end(),uint8_t{128});
    for(int y=0;y<size.h;++y){
        for(int x=0;x<size.w;++x){
            int column=x+4*offset;
            int tile=(column/20+2*(y/24))%5;
            image->data.at(size_t(y*size.w+x))=uint8_t(36+tile*40+(column+y)%24);
        }
    }
    image->pts=40000*offset;
    return image;
}

int main(){
    Engine engine({25,1});
    std::array<Image,8> frames;
    for(int i=0;i<8;i++)frames.at(size_t(i))=movingFrame(i);
    for(int i=1;i<=5;i++){
        auto job=std::make_shared<Pair>();
        job->index=i;
        job->before=frames.at(size_t(i-1));
        job->source={frames.at(size_t(i)),frames.at(size_t(i+1))};
        job->after=frames.at(size_t(i+2));
        engine.submit(job);
        auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(10);
        while(!job->ready.load()){
            if(std::chrono::steady_clock::now()>=deadline)return 2;
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
        if((job->result!=1&&job->result!=2)||!job->warp.usable()){
            std::fprintf(stderr,"Missing midpoint at %d, result %d\n",i,job->result);
            return 1;
        }
        if(std::none_of(job->warp.xy.begin(),job->warp.xy.end(),[](float v){return std::abs(v)>0.5f;}))
            return 3;
    }
}
