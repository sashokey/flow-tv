#pragma once
#include "profiles.h"
#include "warp.h"
#include <algorithm>
#include <atomic>
#include <deque>
#include <memory>
#include <stdexcept>
#include <utility>

struct Pixels {
    uint32_t texture=0;
    int64_t pts=0;
    Size size;
    std::vector<uint8_t> data;
    static size_t storage(Size size){
        if(!size.w && !size.h)return 0;
        if(size.w<=0 || size.h<=0 || size.w%2 || size.h%2)throw std::invalid_argument("frame dimensions");
        const uint64_t area=uint64_t(size.w)*uint64_t(size.h);
        if(area+area/2>SIZE_MAX)throw std::invalid_argument("frame storage");
        return size_t(area+area/2);
    }
    explicit Pixels(Size s):size(s),data(storage(s)){}
    std::span<const uint8_t> plane(size_t index)const{
        const size_t luma=data.size()/3*2;
        const size_t chroma=luma/4;
        if(index>2)throw std::out_of_range("plane");
        return std::span(data).subspan(index?luma+(index-1)*chroma:0,index?chroma:luma);
    }
};
using Image=std::shared_ptr<Pixels>;

struct Pair {
    std::array<Image,2> source;
    Image before,after;
    int index=0;
    Ns due=0;
    Ns halfSpan=0;
    Warp warp;
    int result=0;
    std::atomic<bool> ready=false;
    int position() const { return 2*index+1; }
};
using Job=std::shared_ptr<Pair>;
using PendingMotion=std::weak_ptr<Pair>;

template<class Worker> class Sequence {
    Rate src;
    Worker& engine;
    std::deque<Job> pairs;
    int index=0;
    Image previous,older;
    Job deferred;
    Ns clock=0;
    int64_t firstPts=0;
    Ns previousOffset=0;
    bool midpoint=false;
    bool finished=false;
    bool firstShown=false;
    int64_t visiblePosition=0;

    Ns mediaOffset(int64_t pts)const{
        constexpr Ns microsecond=1000;
        constexpr Ns rounding=1000*microsecond;
        if(firstPts<0 || pts<firstPts || pts>INT64_MAX/microsecond)
            throw std::domain_error("timestamp");
        const Ns elapsed=(pts-firstPts)*microsecond;
        const Ns nominal=stamp(int64_t(index)+1,src);
        const Ns rounded=std::abs(elapsed-nominal)<=rounding ? nominal : elapsed;
        if(previousOffset>INT64_MAX-microsecond)throw std::domain_error("timestamp");
        const Ns offset=std::max(rounded,previousOffset+microsecond);
        if(clock>INT64_MAX-offset)throw std::domain_error("timestamp");
        return offset;
    }

    void send(const Image& next){
        if(!deferred)return;
        if(deferred->source[0]->data.empty()||deferred->source[1]->data.empty()){
            deferred->ready.store(true);
            deferred.reset();
            return;
        }
        if(deferred->before->data.empty())deferred->before=deferred->source[0];
        deferred->after=next->data.empty()?deferred->source[1]:next;
        engine.submit(PendingMotion(deferred));
        deferred.reset();
    }
public:
    Sequence(Rate fps,Worker& worker):src(fps),engine(worker){}
    int64_t visible()const{return visiblePosition;}
    size_t backlog() const {return pairs.size();}
    void resume(Ns elapsed){
        if(clock)clock+=elapsed;
        for(auto& job:pairs)job->due+=elapsed;
    }
    template<class Display> void preview(Display& view,const Image& first){
        if(previous||finished||firstShown)throw std::logic_error("preview");
        view.video(first);
        firstShown=true;
    }
    void add(Image image,Ns arrival){
        if(finished||!image)throw std::logic_error("sequence");
        if(!previous){
            firstPts=image->pts;
            previous=image;
            return;
        }
        send(image);
        if(!index){
            clock=arrival+audioOffset-2*stamp(1,src);
            midpoint=firstShown;
        }
        auto job=std::make_shared<Pair>();
        job->source[0]=previous;
        job->source[1]=image;
        job->before=older?older:previous;
        job->index=index;
        const Ns offset=mediaOffset(image->pts);
        job->due=clock+previousOffset;
        job->halfSpan=(offset-previousOffset)/2;
        previousOffset=offset;
        deferred=job;
        ++index;
        pairs.push_back(job);
        older=previous;
        previous=image;
    }
    void finish(Image image,Ns arrival){
        if(finished)return;
        if(image)add(image,arrival);
        finished=true;
        if(!previous||(!index&&firstShown))return;
        send(previous);
        auto tail=std::make_shared<Pair>();
        tail->source[0]=previous;
        tail->due=index ? clock+previousOffset : arrival+submissionLead;
        pairs.push_back(tail);
    }
    Ns next() const {
        if(pairs.empty())return INT64_MAX;
        auto& pair=*pairs.front();
        return pair.due+(midpoint?pair.halfSpan:0)-submissionLead;
    }
    template<class Display> bool show(Display& view,Ns time){
        if(pairs.empty()||time<next())return false;
        auto& pair=*pairs.front();
        if(midpoint){
            const bool superseded=pairs.size()>1&&time>=pairs[1]->due-submissionLead;
            if(!superseded&&!pair.ready.load())return false;
            if(superseded||(pair.result!=1&&pair.result!=2)||!pair.warp.usable()){
                midpoint=false;
                pairs.pop_front();
                return false;
            }
            view.render(pair.source,pair.warp,pair.due+pair.halfSpan);
            visiblePosition=std::midpoint(pair.source[0]->pts,pair.source[1]->pts);
        }else{
            view.video(pair.source[0],pair.due);
            visiblePosition=pair.source[0]->pts;
        }
        midpoint=!midpoint && bool(pair.source[1]);
        if(!midpoint)pairs.pop_front();
        return true;
    }
};
