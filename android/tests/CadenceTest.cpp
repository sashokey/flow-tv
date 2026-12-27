#include <cassert>
#include <vector>
#include <string>
#include <variant>
#include "../native/sequence.h"

static constexpr Rate screen{60000,1001};

static void testCadence() {
    for(auto fps: {Rate{24000,1001}, Rate{24,1}, Rate{25,1}, Rate{30000,1001}}){
        auto dst=target(fps,screen);
        assert(dst.n==2*fps.n && dst.d==fps.d);
        for(int i=1;i<=10000;i++){
            int64_t actual=stamp(i,dst);
            assert(actual>stamp(i-1,dst));
            assert(std::abs(actual*dst.n-i*1000000000LL*dst.d)<=dst.n/2);
        }
    }
    assert(!target({30,1},screen).n);
    assert(target({30,1},displayRate(59.999)).n==60);
    assert(!target({30,1},displayRate(59.94006)).n);
    assert(target({30000,1001},displayRate(59.94)).n==60000);
    assert(target({25,1},displayRate(49.999)).n==50);
    assert(!displayRate(0).n);
    assert(!target({0,1},screen).n);
    assert(!target({24,0},screen).n);
    auto fitted=fit(3840,2160,1920,1080);
    assert(fitted.w==1920 && fitted.h==1080);
    assert(fit(1280,720,1920,1080).w==1280);
    auto options=profileOptions({48000,1001});
    for(auto& text:options)assert(text.find("fast:2")!=std::string::npos);
    for(auto setting:{"exact:true","overlap:0","distance:-4","distance:-6","width:1050","satd:false","refine:[]"})
        assert(options[1].find(setting)!=std::string::npos);
    for(auto setting:{"num:48000,den:1001","algo:23","scene:{mode:0","force13:false","blend:false","zero:0","scene:2080801","cover:80","dedup:0"})
        assert(options[2].find(setting)!=std::string::npos);
}

struct Queue {
    std::vector<Job> jobs;
    void submit(PendingMotion job){ jobs.push_back(job.lock()); }
    void complete() {
        for(auto& job:jobs) {
            job->warp.algorithm=23;
            job->warp.phase=128;
            job->warp.grid={1,1};
            job->warp.block={16,16};
            job->warp.xy.resize(4);
            job->warp.extended.resize(4);
            job->warp.coverage.resize(2);
            job->result=1;
            job->ready=true;
        }
    }
};

struct Output {
    std::vector<int> order;
    std::vector<Ns> targets;
    void video(const Image& image,Ns target=0){
        order.push_back(2*int(image->texture));
        targets.push_back(target);
    }
    void render(const std::array<Image,2>& pair,const Warp& warp,Ns target=0) {
        assert(pair[1]->texture==pair[0]->texture+1);
        assert(warp.phase==128 && warp.algorithm==23);
        order.push_back(2*int(pair[0]->texture)+1);
        targets.push_back(target);
    }
    void swap(){}
};

static Image image(int index, int luma){
    auto frame=std::make_shared<Pixels>(Size{8,8});
    assert(index>=0);
    frame->texture=uint32_t(index);
    frame->pts=stamp(index,Rate{24000,1001})/1000;
    std::fill(frame->data.begin(),frame->data.end(),luma);
    return frame;
}

static void testDrain(int n){
    Output output;
    Queue queue;
    Sequence timeline({24000,1001},queue);
    for(int i=0;i<n;++i){
        auto value=image(i,i%3==0?0:255);
        if(i+1==n)timeline.finish(value,1);else timeline.add(value,1);
        queue.complete();
        while(timeline.backlog()>1)timeline.show(output,timeline.next());
    }
    while(timeline.backlog())timeline.show(output,timeline.next());
    assert(output.order.size()==size_t(std::max(0,2*n-1)));
    assert(queue.jobs.size()==size_t(std::max(0,n-1)));
    for(int i=0;i<int(output.order.size());++i)assert(output.order[size_t(i)]==i);
    for(int i=0;i<n-1;++i)assert(queue.jobs[size_t(i)]->position()==2*i+1);
}

static void testUniformEveryPair(){
    for(int change:{0,1,255}){
        Output output;
        Queue queue;
        Sequence timeline({25,1},queue);
        timeline.add(image(0,0),1);
        timeline.finish(image(1,change),1);
        queue.complete();
        while(timeline.backlog())timeline.show(output,timeline.next());
        assert((output.order==std::vector<int>{0,1,2}));
    }
}

static void testDisplayDeadlines(){
    static_assert(submissionLead==36000000 && audioOffset==480000000 && threads==4);
    for(auto fps:{Rate{24000,1001},Rate{24,1},Rate{25,1},Rate{30000,1001},Rate{30,1}}){
        Queue queue;
        Output output;
        Sequence timeline(fps,queue);
        for(int i=0;i<3;i++){
            auto frame=image(i,0);
            frame->pts=stamp(i,fps)/1000;
            timeline.add(frame,1000000000+stamp(i,fps));
        }
        timeline.finish({},1200000000);
        queue.complete();
        const Ns first=timeline.next()+submissionLead;
        const Ns resume=200000000;
        while(timeline.backlog()){
            if(output.order.size()==2)timeline.resume(resume);
            const auto start=timeline.next();
            assert(timeline.show(output,start+1000000));
            assert(output.targets.back()==start+submissionLead);
        }
        assert(output.targets.size()==5);
        assert(output.targets.front()==first);
        assert(output.targets.at(1)==first+stamp(1,fps)/2);
        assert(output.targets.at(2)==first+stamp(1,fps)+resume);
        assert(output.targets.back()==first+stamp(2,fps)+resume);
    }
}

static void testQueuePressure(){
    Queue queue;
    Output output;
    Sequence timeline({24,1},queue);
    for(int i=0;i<14;i++)timeline.add(image(i,0),stamp(i,{24,1})+1);
    timeline.finish(image(14,255),800000000);
    auto before=timeline.next();
    timeline.resume(9000000000);
    assert(timeline.next()==before+9000000000);
    timeline.show(output,before);
    assert(output.order.empty());
    timeline.show(output,timeline.next());
    timeline.show(output,timeline.next());
    assert(output.order.size()==1);
    queue.complete();
    while(timeline.backlog())timeline.show(output,timeline.next());
    assert(output.order.size()==29);
}

static void testInvalidGraphOutput(){
    for(int error:{1,2,3}){
        Queue queue;
        Output output;
        Sequence timeline({24,1},queue);
        timeline.add(image(0,0),1);
        timeline.finish(image(1,10),2);
        queue.complete();
        auto& job=*queue.jobs[0];
        if(error==1)job.result=3;
        if(error==2)job.warp.algorithm=13;
        if(error==3)job.warp.phase=127;
        timeline.show(output,timeline.next());
        timeline.show(output,timeline.next());
        while(timeline.backlog())timeline.show(output,timeline.next());
        assert((output.order==std::vector<int>{0,2}));
        assert(timeline.visible()==image(1,10)->pts);
    }
}

static void testSingleMissingMidpoint(){
    Queue queue;
    Output output;
    Sequence timeline({24,1},queue);
    for(int i=0;i<5;++i)timeline.add(image(i,0),stamp(i,{24,1}));
    timeline.finish({},stamp(5,{24,1}));
    queue.complete();
    queue.jobs.at(1)->result=-1;
    while(timeline.backlog())timeline.show(output,timeline.next());
    assert((output.order==std::vector<int>{0,1,2,4,5,6,7,8}));
}

static void testLateJobDoesNotBlockVideo(){
    Queue queue;
    Output output;
    Sequence timeline({24,1},queue);
    timeline.add(image(0,0),1);
    timeline.add(image(1,1),2);
    timeline.finish(image(2,2),3);
    assert(timeline.show(output,timeline.next()));
    assert(!timeline.show(output,timeline.next()));
    timeline.show(output,timeline.next()+50000000);
    assert(timeline.backlog()==2);
    queue.complete();
    while(timeline.backlog())timeline.show(output,timeline.next());
    assert((output.order==std::vector<int>{0,2,3,4}));
}

struct StalledWorker {
    using Task=std::variant<Job,std::weak_ptr<Pair>>;
    std::deque<Task> pending;
    void submit(Task task){pending.push_back(std::move(task));}
};

static void testMotionDimensions(){
    auto wide=motionSize({1920,1080});
    assert(wide.w==480&&wide.h==272);
    auto small=motionSize({640,360});
    assert(small.w==320&&small.h==180);
    auto invalid=motionSize({63,1080});
    assert(!invalid.w&&!invalid.h);
    for(auto video:{Size{64,64},Size{720,1280},Size{3840,1600},Size{854,480}}){
        const auto analysis=motionSize(video);
        assert(analysis.w>0 && analysis.w%8==0 && analysis.w<=480);
        assert(analysis.h>0 && analysis.h%4==0 && analysis.h<=480);
    }
}

static void testStalledMotionReleasesVideoSlots(){
    StalledWorker worker;
    Output output;
    Sequence timeline({25,1},worker);
    std::vector<std::weak_ptr<Pixels>> textures;
    for(int i=0;i<80;i++){
        auto source=image(i,i);
        source->pts=40000*i;
        textures.push_back(source);
        timeline.add(source,1000000000LL+40000000LL*i);
        if(i<3)continue;
        const auto due=timeline.next();
        assert(timeline.show(output,due));
        assert(!timeline.show(output,due+40000000));
        assert(output.order.back()==2*(i-3));
    }
    assert(textures.at(70).expired());
    assert(!textures.back().expired());
}

static void testCompletedMotionCannotDelayTheNextOriginal(){
    Queue queue;
    Output output;
    Sequence timeline({25,1},queue);
    for(int i=0;i<4;++i){
        auto source=image(i,i);
        source->pts=40000*i;
        timeline.add(source,1000000000+40000000*i);
    }
    timeline.finish({},1200000000);
    queue.complete();
    const auto start=timeline.next();
    assert(timeline.show(output,start));
    assert(!timeline.show(output,start+40000000));
    assert(timeline.show(output,start+40000000));
    assert(timeline.show(output,start+60000000));
    assert((output.order==std::vector<int>{0,2,3}));
}

static void testUnavailableReadback(){
    Queue queue;
    Output output;
    Sequence timeline({24,1},queue);
    for(int i=0;i<5;++i){
        auto item=image(i,0);
        if(i==1)item->data.clear();
        timeline.add(item,stamp(i,{24,1}));
    }
    timeline.finish({},200000000);
    queue.complete();
    while(timeline.backlog())timeline.show(output,timeline.next());
    assert((output.order==std::vector<int>{0,2,4,5,6,7,8}));
}

static void testPausedSeekAndNewGeneration(){
    Output output;
    for(int batch:{0,1}){
        Queue queue;
        Sequence timeline({24,1},queue);
        int start=batch*20;
        auto first=image(start,0);
        const auto previous=output.targets.size();
        timeline.preview(output,first);
        assert(output.targets.size()==previous+1 && output.targets.back()==0);
        timeline.add(first,1);
        timeline.add(image(start+1,60),2);
        timeline.finish(image(start+2,100),3);
        queue.complete();
        while(timeline.backlog())timeline.show(output,timeline.next());
    }
    assert((output.order==std::vector<int>{0,1,2,3,4,40,41,42,43,44}));
}
static void testSourceTimedPairs(){
    Queue queue;
    Output output;
    Sequence timeline({25,1},queue);
    constexpr Ns first=5200000;
    constexpr Ns arrival=7300000000;
    constexpr Ns shift=1100000000;
    const std::vector<Ns> points={0,40000,60000,80000,100000,161000,240000,280000,360000};
    for(size_t i=0;i<points.size();++i){
        auto frame=image(int(i),1);
        frame->pts=first+points[i];
        if(i+1==points.size())timeline.finish(frame,arrival);
        else timeline.add(frame,arrival);
    }
    queue.complete();
    const auto base=timeline.next();
    for(size_t i=0;i<2*points.size()-1;++i){
        if(i==6)timeline.resume(shift);
        size_t left=i/2,right=(i+1)/2;
        Ns offset=(points[left]+points[right])*500;
        auto expected=base+offset+(i>=6?shift:0);
        assert(timeline.next()==expected);
        assert(!timeline.show(output,expected-1));
        assert(timeline.show(output,expected));
        assert(timeline.visible()==first+offset/1000);
        assert(output.order.back()==int(i));
    }
    assert(!timeline.backlog());
    assert(queue.jobs.size()==points.size()-1);
}

static void testRoundingPreservesOrder(){
    Queue queue;
    Output output;
    Sequence timeline({25,1},queue);
    const std::vector<Ns> points={0,80020,80030,119990,119995,200000};
    for(size_t i=0;i<points.size();++i){
        auto frame=image(int(i),1);
        frame->pts=points[i];
        timeline.add(frame,1000000000);
    }
    timeline.finish({},1000000000);
    queue.complete();
    Ns last=0;
    while(timeline.backlog()){
        auto due=timeline.next();
        assert(due>last);
        assert(timeline.show(output,due));
        last=due;
    }
    assert(output.order.size()==points.size()*2-1);
}

static void testRoundedConstantRate(){
    Queue queue;
    Output output;
    Rate rate{24000,1001};
    Sequence timeline(rate,queue);
    for(int i=0;i<12;++i){
        auto frame=image(int(i),1);
        frame->pts=(stamp(i,rate)+500000)/1000000*1000;
        if(i==11)timeline.finish(frame,1000000000);
        else timeline.add(frame,1000000000);
    }
    queue.complete();
    const auto base=timeline.next();
    for(int i=0;i<23;++i){
        assert(std::abs(timeline.next()-base-stamp(i,target(rate,screen)))<=1);
        assert(timeline.show(output,timeline.next()));
    }
}

static bool validPixelStorage(){
    Pixels image({8,4});
    assert(image.data.size()==48);
    assert(image.plane(0).data()==image.data.data());
    assert(image.plane(1).data()==&image.data.at(32));
    assert(image.plane(2).data()==&image.data.at(40));
    for(Size size:{Size{3,4}, Size{4,3}, Size{-2,-2}, Size{0,2}}){
        try {
            Pixels invalid(size);
            return false;
        } catch(const std::invalid_argument&) {}
    }
    return true;
}

static bool validWarpInput(){
    Warp warp;
    GpuParams params{};
    params.pel=2;
    params.algorithm=23;
    params.phase=128;
    params.blockW=params.blockH=8;
    std::array<int,2> grid{1,1};
    std::array<int16_t,8> motion{-1,2,-3,4,5,-6,7,-8};
    std::array<uint8_t,2> masks{9,10};
    Warp::receive(&warp,&params,grid.data(),motion.data(),masks.data());
    assert(warp.usable());
    assert((warp.xy==std::vector<float>{-1,2,-3,4}));
    assert((warp.extended==std::vector<float>{5,-6,7,-8}));
    assert((warp.coverage==std::vector<uint8_t>{9,10}));
    Warp invalid;
    params.blockW=INT32_MAX;
    Warp::receive(&invalid,&params,grid.data(),motion.data(),masks.data());
    return invalid.grid.w==0;
}

static void testScheduledSwap(){
    Queue queue;
    Output output;
    const Ns advance=40000000;
    Sequence timeline({25,1},queue,advance);
    for(int i=0;i<4;i++){
        auto source=image(i,i);
        source->pts=40000*i;
        timeline.add(source,1000000000+40000000*i);
    }
    timeline.finish({},1200000000);
    queue.complete();
    const auto start=timeline.next();
    assert(!timeline.show(output,start-1));
    assert(timeline.show(output,start));
    assert(output.targets.at(0)==start+submissionLead+advance);
    assert(timeline.show(output,start+40000000));
    assert(output.targets.at(1)==output.targets.at(0)+20000000);
    assert(timeline.show(output,start+40000000));
    assert(output.targets.at(2)==output.targets.at(0)+40000000);
    assert((output.order==std::vector<int>{0,1,2}));
}

static void testAudioDrift(Rate fps,Ns refresh,Ns interval){
    const Ns start=1000000000;
    for(int direction:{-1,1}){
        Queue queue;
        Output output;
        Ns nextSample=0;
        Sequence timeline(fps,queue,2*refresh);
        for(int i=0;i<80;i++){
            auto frame=image(i,i);
            frame->pts=stamp(i,fps)/1000;
            timeline.add(frame,start+stamp(i+1,fps));
            queue.complete();
        }
        timeline.finish({},start+stamp(81,fps));
        queue.complete();
        const auto first=timeline.next()+submissionLead+2*refresh;
        while(timeline.backlog()){
            assert(timeline.show(output,timeline.next()));
            const auto deadline=timeline.deadline();
            const auto sampled=deadline-30000000;
            const auto expected=first+stamp(int64_t(output.order.size())-1,Rate{2*fps.n,fps.d})+direction*30000000;
            double audio=double(timeline.visible())/1e6-double(expected+refresh/2-sampled)/1e9;
            if(sampled>=nextSample){
                timeline.synchronize(audio,sampled,refresh);
                nextSample=sampled+interval;
            }
            assert(timeline.deadline()==deadline);
        }
        assert(output.targets.size()==159);
        const bool fullRate=std::abs(stamp(1,fps)-2*refresh)<=1;
        const Ns drift=fullRate&&direction<0?0:direction*30000000;
        assert(std::abs(output.targets.back()-first-stamp(79,fps)-drift)<3000000);
        for(size_t i=1;i<output.targets.size();i++){
            auto elapsed=output.targets.at(i)-output.targets.at(i-1);
            assert(elapsed>=refresh-1&&elapsed<=21500000);
        }
    }
}

static void testLateScheduledMotion(){
    Queue queue;
    Output output;
    const Ns advance=40000000;
    Sequence timeline({25,1},queue,advance);
    for(int i=0;i<4;i++){
        auto source=image(i,i);
        source->pts=40000*i;
        timeline.add(source,1000000000+40000000*i);
    }
    timeline.finish({},1200000000);
    queue.complete();
    assert(timeline.show(output,timeline.next()));
    const auto first=timeline.deadline();
    assert(timeline.show(output,first+6000000));
    assert(output.order.back()==1);
    assert(timeline.show(output,first+12000000));
    assert(output.order.back()==2);
    assert(!timeline.show(output,first+61000000));
    assert(timeline.show(output,first+62000000));
    assert(output.order.back()==4);
}

static void testSwapTiming(){
    SwapTiming timing;
    constexpr Ns first=1000000000;
    constexpr Ns refresh=20000000;
    constexpr Ns step=20854000;
    assert(timing.schedule(first,first-30000000,refresh)==first);
    const auto nearDeadline=first+step;
    const auto ready=nearDeadline-14000000;
    assert(timing.schedule(nearDeadline,ready,refresh)>=ready+refresh);
    timing.reset();
    Ns last=timing.schedule(first+step,first+step+1800000,refresh);
    assert(last>first+step+1800000&&last<=first+step+refresh);
    for(int i=2;i<60;i++){
        const Ns next=first+i*step;
        Ns target=timing.schedule(next,next-30000000,refresh);
        assert(target-last>=refresh);
        assert(target>=next&&target<=next+refresh);
        if(i>30)assert(target==next);
        last=target;
    }
    for(int i=60;i<120;i++){
        const Ns next=first+i*step;
        Ns target=timing.schedule(next,next+10000000,refresh);
        assert(target-last>=refresh);
        assert(target<=next+refresh);
        last=target;
    }
    timing.reset();
    assert(timing.schedule(first,first-30000000,refresh)==first);
    assert(timing.schedule(0,first,refresh)==0);
    assert(timing.schedule(first,first,0)==first);
}

static void testSwapCompletion(){
    constexpr Ns refresh=20000000;
    constexpr Ns step=20854167;
    constexpr Ns first=1000000000;
    const Ns returned=first-13308000;
    SwapTiming timing;
    assert(timing.schedule(first,first-refresh,refresh)==first);
    timing.complete(returned);
    assert(timing.deadline()==first);
    const Ns second=timing.schedule(first+step,returned+9000000,refresh);
    assert(second==returned+2*refresh);
    Ns last=second;
    for(int i=2;i<=10;i++){
        timing.complete(last-2*refresh);
        const Ns next=first+i*step;
        const Ns scheduled=timing.schedule(next,next-2*refresh,refresh);
        assert(scheduled>=last+refresh);
        assert(scheduled<=next+refresh);
        last=scheduled;
    }
    assert(last==first+10*step);
    timing.complete(last+3*refresh);
    assert(timing.schedule(first+11*step,last+3*refresh,refresh)==first+11*step+refresh);
    timing.complete(last+4*refresh);
    timing.reset();
    assert(timing.schedule(first,first-2*refresh,refresh)==first);
}

static void testInitialAlignment(){
    const Ns refresh=20000000;
    Queue queue;
    Output output;
    Sequence timeline({24000,1001},queue,2*refresh);
    for(int i=0;i<8;i++){
        auto source=image(i,i);
        source->pts+=2000000;
        timeline.add(source,1000000000+stamp(i+1,Rate{24000,1001}));
    }
    queue.complete();
    const auto original=timeline.next();
    assert(timeline.awaitingAnchor());
    timeline.synchronize(1.7,1000000000,refresh);
    timeline.synchronize(1.7,1030000000,refresh);
    assert(timeline.next()==original);
    timeline.synchronize(1.75,1080000000,refresh);
    assert(!timeline.awaitingAnchor());
    assert(timeline.next()==1320000000-submissionLead-2*refresh);
    assert(timeline.show(output,timeline.next()));
    assert(timeline.deadline()==1320000000);
    timeline.synchronize(0,1320000000,refresh);
    assert(timeline.show(output,timeline.next()));
    assert(timeline.deadline()==1320000000+stamp(1,Rate{24000,1001})/2);
}

static void testDelayedSubmission(){
    Queue queue;
    Output output;
    Sequence timeline({25,1},queue,40000000);
    for(int i=0;i<4;i++){
        auto source=image(i,i);
        source->pts=40000*i;
        timeline.add(source,1000000000+40000000*i);
    }
    timeline.finish({},1200000000);
    queue.complete();
    assert(timeline.show(output,timeline.next()));
    const auto first=timeline.deadline();
    assert(timeline.show(output,first+25000000,15000000));
    assert(output.order.back()==1);
    assert(timeline.show(output,first+34000000,15000000));
    assert(!timeline.show(output,first+76000000,15000000));
    assert(timeline.show(output,first+77000000,15000000));
    assert(output.order.back()==4);
}

static void testFirstSubmission(){
    Queue queue;
    Output output;
    constexpr Ns refresh=20000000;
    Sequence timeline({25,1},queue,2*refresh);
    for(int i=0;i<5;i++){
        auto source=image(i,i);
        source->pts=40000*i;
        timeline.add(source,1000000000+40000000*i);
    }
    queue.complete();
    const auto normal=timeline.next();
    const auto early=timeline.next(true);
    assert(normal-early==2*refresh);
    assert(!timeline.show(output,early,0,false));
    assert(timeline.show(output,early,0,true));
    assert(output.targets.at(0)==normal+submissionLead+2*refresh);
    assert(timeline.show(output,timeline.next(true),0,true));
    assert(output.targets.at(1)==output.targets.at(0)+refresh);
    assert(!timeline.show(output,timeline.next(true)));
    assert(timeline.show(output,timeline.next()));
    assert(output.targets.at(2)==output.targets.at(1)+refresh);
}

int main(){
    testFirstSubmission();
    testDelayedSubmission();
    testInitialAlignment();
    testSwapTiming();
    testSwapCompletion();
    testLateScheduledMotion();
    testAudioDrift({24000,1001},20000000,0);
    testAudioDrift({24000,1001},20000000,250000000);
    testAudioDrift({25,1},20000000,250000000);
    testAudioDrift({30,1},16666667,250000000);
    testScheduledSwap();
    if(!validPixelStorage())return 21;
    if(!validWarpInput())return 22;
    testSourceTimedPairs();
    testRoundedConstantRate();
    testRoundingPreservesOrder();
    testPausedSeekAndNewGeneration();
    testCadence();
    testMotionDimensions();
    testStalledMotionReleasesVideoSlots();
    testCompletedMotionCannotDelayTheNextOriginal();
    for(int count:{0,1,2,3,605})testDrain(count);
    testUniformEveryPair();
    testDisplayDeadlines();
    testQueuePressure();
    testLateJobDoesNotBlockVideo();
    testUnavailableReadback();
    testInvalidGraphOutput();
    testSingleMissingMidpoint();
}
