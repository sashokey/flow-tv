#pragma once
#include <algorithm>
#include <array>
#include <deque>
#include <cstdint>
#include <cstdlib>
#include <stdexcept>
#include <optional>
#include <utility>

struct InterruptedStream {};

inline bool playbackStalled(bool paused,bool buffering,int64_t idleNs){
    constexpr int64_t second=1000000000;
    return !paused && idleNs>(buffering?30:15)*second;
}

template<class Pending,class Consume,class Present>
void playbackTurn(Pending pending,Consume consume,Present present){
    if(pending())consume();
    if(!pending())present();
}

class OutputClock {
    std::optional<int64_t> suspended;
public:
    bool stopped()const{return suspended.has_value();}
    int64_t transition(bool paused,bool buffering,int64_t time){
        if(paused||buffering){
            if(!suspended)suspended=time;
            return 0;
        }
        if(!suspended)return 0;
        auto interval=time-*suspended;
        suspended.reset();
        return interval;
    }
};

class Timeline {
    enum class State { Running, Requested, Seeking, Restarted, Closed };
    State state=State::Running;
    int64_t lower, upper, length=0, cursor=0, target=0, last=-1;
    uint64_t epoch=1;
    bool frozen=false;
    struct Scheduled {
        int64_t pts, due;
    };
    std::deque<Scheduled> output;
    bool trackingOutput=false;
    bool resumeFromOutput=false;
    int64_t periodUs=0;
    std::array<int64_t,4> recent{-1,-1,-1,-1};
    unsigned consecutive=0;
    uint64_t opening=0;
    std::optional<int64_t> requested;
    std::optional<int64_t> lateFrame;

    bool followsSeek(int64_t pts){
        if(pts<target-1000)return false;
        const auto tolerance=std::max<int64_t>(250000,periodUs+3000);
        if(pts-target<=tolerance)return true;
        if(cursor>target && std::abs(pts-cursor)<=tolerance)return true;
        auto prior=std::exchange(lateFrame,pts);
        return prior && pts>*prior && pts-*prior<=tolerance;
    }
public:
    Timeline(int64_t start,int64_t end):lower(start),upper(end),cursor(start),target(start){
        if(start<0 || (end && end<=start) || (!end && start))throw std::invalid_argument("window");
    }
    int64_t limit() const { return upper?upper:length; }
    bool prematureEnd() const {
        constexpr int64_t endToleranceUs=3000000;
        return limit()>0 && limit()-cursor>endToleranceUs;
    }
    int64_t position()const{
        if(!trackingOutput&&(periodUs>0||!output.empty()))return target;
        return cursor;
    }
    uint64_t generation() const {return epoch;}
    bool paused() const {return frozen;}
    bool waiting() const {return state==State::Requested||state==State::Seeking;}
    bool contains(int64_t pts) const {return pts>=lower && (!upper || pts<upper);}
    int64_t clamp(int64_t value)const{
        int64_t high=limit();
        return std::max(lower,high?std::min(high-100000,value):value);
    }
    void cadence(int64_t nanoseconds){
        periodUs=nanoseconds/1000;
        if(!target)opening=epoch;
    }
    void request(int64_t targetUs){requested=targetUs;}
    std::optional<int64_t> takeRequest(bool loaded){
        if(!loaded || (state!=State::Running && !(state==State::Restarted && lateFrame)))return {};
        return std::exchange(requested,std::nullopt);
    }
    bool hasRequest()const{return requested.has_value();}
    void duration(int64_t value){if(value>0)length=value;}
    void update(int64_t pts){
        if(!frozen && !waiting() && !trackingOutput && contains(pts))cursor=pts;
    }
    void presented(int64_t pts){
        if(!contains(pts))throw std::runtime_error("output_time");
        trackingOutput=true;
        cursor=pts;
    }
    void submit(int64_t pts,int64_t due){
        if(!contains(pts))throw std::runtime_error("output_time");
        output.push_back({pts,due});
    }
    void advance(int64_t now){
        while(!output.empty()&&output.front().due<=now){
            presented(output.front().pts);
            output.pop_front();
        }
    }
    bool shown()const{return trackingOutput;}
    bool pendingOutput()const{return !output.empty();}
    void setPaused(bool value){
        if(value==frozen)return;
        if(value)resumeFromOutput=trackingOutput;
        else if(resumeFromOutput&&!requested)request(cursor);
        frozen=value;
    }
    void replace(int64_t value){
        ++epoch;
        output.clear();
        trackingOutput=false;
        resumeFromOutput=false;
        target=cursor=clamp(value);
        last=-1;
        lateFrame.reset();
        state=State::Restarted;
    }
    int64_t seekTo(int64_t value){
        replace(value);
        state=State::Requested;
        return target;
    }
    void seeking(){if(state==State::Requested)state=State::Seeking;}
    void restart(){if(state==State::Seeking)state=State::Restarted;}
    bool accept(uint64_t batch,int64_t pts){
        if(batch!=epoch||state==State::Closed||waiting()||!contains(pts)||pts<=last)return false;
        if(state==State::Restarted && target>0 && !followsSeek(pts))return false;
        last=pts;
        state=State::Running;
        return true;
    }
    std::optional<int64_t> decoded(uint64_t batch,int64_t pts){
        if(!contains(pts))return {};
        int64_t position=pts;
        const bool shifted=epoch==opening&&recent.back()!=last;
        const bool collision=shifted&&std::abs(pts-last)<=1000;
        if(pts<=last||collision){
            if(epoch!=opening||(trackingOutput&&!shifted)||frozen||periodUs<=0||consecutive<2||
                    (!shifted&&last-pts<periodUs/4)||last-pts>2*periodUs||last>INT64_MAX-periodUs||
                    std::find(recent.begin(),recent.end(),pts)!=recent.end())return {};
            position=last+(collision?periodUs/2:periodUs);
        }
        const int64_t prior=last;
        if(!accept(batch,position))return {};
        if(epoch==opening){
            consecutive=prior>=0&&std::abs(position-prior-periodUs)<=1000?consecutive+1:0;
            std::shift_left(recent.begin(),recent.end(),1);
            recent.back()=pts;
            if(trackingOutput&&position==pts)opening=0;
        }
        return position;
    }
    bool close(){
        if(state==State::Closed)return false;
        state=State::Closed;
        ++epoch;
        return true;
    }
};

class Startup {
    std::optional<int64_t> loadedAt;
public:
    bool timedOutWaitingForFormat(int64_t now){
        constexpr int64_t metadataTimeoutNs=5000000000;
        if(!loadedAt)loadedAt=now;
        return now-*loadedAt>=metadataTimeoutNs;
    }
    static void prepare(Timeline& timeline,int pendingPause){
        if(pendingPause>=0)timeline.setPaused(pendingPause==1);
    }
};
