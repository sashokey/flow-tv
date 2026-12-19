#pragma once
#include "sequence.h"
#include <cstring>
#include <open_svpflow.h>
#include <condition_variable>
#include <thread>
#include <mutex>
#include <atomic>

extern "C" void osvp_gles_enable(int);
extern "C" int osvp_gles_take(const osvp_frame*,void*,decltype(&Warp::receive));
inline int sourcePixels(void* data,int32_t n,uint8_t* const planes[3],const ptrdiff_t strides[3]){
    if(!data||!planes||!strides)return 1;
    auto& sample=*static_cast<Job*>(data);
    if(!sample)return 1;
    auto& pair=*sample;
    int64_t k=int64_t(n)-pair.index;
    if(k< -1||k>2)return 1;
    Image frame=k<0?pair.before:k==2?pair.after:pair.source[size_t(k)];
    if(!frame||frame->data.empty())return 1;
    auto output=foreignBuffer(planes,3);
    auto pitch=foreignBuffer(strides,3);
    for(size_t p=0;p<3;++p){
        const size_t w=size_t(frame->size.w)/(p?2U:1U),h=size_t(frame->size.h)/(p?2U:1U);
        if(!output[p]||pitch[p]<=0||size_t(pitch[p])<w||size_t(pitch[p])>SIZE_MAX/h)return 1;
        const size_t stride=size_t(pitch[p]);
        auto destination=foreignBuffer(output[p],(h-1)*stride+w);
        auto source=frame->plane(p);
        for(size_t y=0;y<h;++y){
            auto row=source.subspan(y*w,w);
            std::copy(row.begin(),row.end(),destination.subspan(y*stride,w).begin());
        }
    }
    return 0;
}
class Engine {
    using Clip=std::unique_ptr<osvp_clip,decltype(&osvp_clip_free)>;
    using Frame=std::unique_ptr<const osvp_frame,decltype(&osvp_frame_free)>;
    osvp_context* ctx=nullptr;
    Rate src;
    std::mutex guard;
    std::condition_variable wake;
    std::deque<PendingMotion> waiting;
    bool stopping=false;
    std::thread worker;
    Job window;
    Clip input{nullptr,osvp_clip_free},clip{nullptr,osvp_clip_free};

    int calculate(const Job& job){
        window=job;
        Size sz=job->source[0]->size;
        if(!clip){
            osvp_video_info info{OSVP_YUV420P8,sz.w,sz.h,src.n,src.d,10000000};
            input.reset(osvp_source(ctx,&info,sourcePixels,nullptr,&window));
            if(!input)return -1;
            auto params=profileOptions({src.n*2,src.d});
            clip.reset(osvp_smooth_fps(ctx,input.get(),params[0].c_str(),params[1].c_str(),params[2].c_str(),0));
            if(!clip)return -1;
            osvp_video_info result{};
            osvp_clip_info(clip.get(),&result);
            if(result.fps_den<=0 || result.fps_num*src.d!=src.n*2*result.fps_den ||
                result.width!=sz.w || result.height!=sz.h || result.format!=OSVP_YUV420P8)return -1;
        }
        int position=job->position();
        osvp_clip_set_end(clip.get(),position);
        Frame frame(osvp_get_frame(clip.get(),position),osvp_frame_free);
        if(!frame)return -1;
        return osvp_gles_take(frame.get(),&job->warp,Warp::receive);
    }
    void loop(){
        while(true){
            Job job;
            {
                std::unique_lock lock(guard);
                wake.wait(lock,[&]{return stopping||!waiting.empty();});
                if(stopping)return;
                job=waiting.front().lock();
                waiting.pop_front();
                if(!job)continue;
            }
            try{job->result=calculate(job);}
            catch(...){job->result=-1;}
            window.reset();
            job->before.reset();
            job->after.reset();
            job->ready.store(true);
        }
    }
public:
    explicit Engine(Rate source):src(source){
        osvp_set_threads(threads);
        osvp_gles_enable(1);
        ctx=osvp_create(nullptr);
        if(!ctx)throw std::runtime_error("engine");
        try{worker=std::thread([this]{loop();});}
        catch(...){osvp_destroy(ctx);osvp_gles_enable(0);throw;}
    }
    void submit(PendingMotion job){
        std::lock_guard lock(guard);
        while(!waiting.empty()&&waiting.front().expired())waiting.pop_front();
        if(stopping||waiting.size()>=queueDepth){
            if(auto skipped=job.lock())skipped->ready.store(true);
            return;
        }
        waiting.push_back(std::move(job));
        wake.notify_one();
    }
    ~Engine(){
        {
            std::lock_guard lock(guard);
            stopping=true;
            wake.notify_one();
        }
        worker.join();
        clip.reset();
        input.reset();
        window.reset();
        osvp_gles_enable(0);
        osvp_destroy(ctx);
    }
};
