#include <cassert>
#include "../native/playback.h"

static void testWindow(){
    Timeline film(0,0);
    assert(film.clamp(0)==0);
    film.duration(100000000);
    assert(film.clamp(90000000)==90000000);
    assert(film.contains(99999999));
    Timeline excerpt(4000000,28000000);
    assert(excerpt.clamp(0)==4000000);
    assert(excerpt.clamp(35000000)<28000000);
    assert(!excerpt.contains(28000000)&&!excerpt.contains(3999999));
    assert(excerpt.contains(4000000));
}

static void testSeekDiscontinuity(){
    Timeline state(4000000,28000000);
    auto previous=state.generation();
    assert(state.accept(previous,4000000));
    auto target=state.seekTo(14000000);
    assert(target==14000000);
    auto gen=state.generation();
    assert(gen!=previous);
    assert(!state.accept(previous,14000000));
    assert(!state.accept(gen,14000000));
    state.restart();
    assert(!state.accept(gen,14000000));
    state.seeking();
    state.restart();
    assert(!state.accept(gen,4050000));
    assert(!state.accept(gen,23000000));
    assert(state.accept(gen,14010000));
    assert(!state.accept(gen,14010000));
    assert(state.accept(gen,14052000));
    state.seekTo(8000000);
    state.seekTo(18000000);
    state.seeking();
    state.restart();
    assert(!state.accept(gen,14094000));
    assert(state.accept(state.generation(),18001000));
}

static void testReplaceWhileQueued(){
    Timeline state(0,0);
    auto first=state.generation();
    assert(state.accept(first,1));
    state.replace(10000000);
    assert(!state.accept(first,10000000));
    assert(state.accept(state.generation(),10000000));
    assert(state.close());
    assert(!state.close());
    assert(!state.accept(state.generation(),10041000));
}

static void testSurfaceRecreated(){
    Timeline state(0,0);
    state.duration(90000000);
    state.update(30200000);
    auto before=state.generation();
    state.replace(state.position());
    assert(state.position()==30200000);
    assert(!state.accept(before,30242000));
    assert(state.accept(state.generation(),30242000));
}

static void testPauseAtEof(){
    Timeline state(0,25000000);
    state.update(24900000);
    state.setPaused(true);
    state.update(25000000);
    assert(state.position()==24900000);
    state.seekTo(1000000);
    assert(state.paused() && state.position()==1000000);
    state.seeking();
    state.restart();
    state.setPaused(false);
    state.update(1040000);
    assert(state.position()==1040000);
}

static void testIrregularTimestamps(){
    Timeline run(0,0);
    run.cadence(41708333);
    for(auto time : {0, 42000, 63000, 84000, 105000, 167600, 251000, 292700}){
        assert(run.accept(1,time));
        assert(!run.accept(1,time));
        assert(!run.accept(1,time-1));
    }
    assert(run.accept(1,376100));
    run.replace(10000000);
    assert(!run.accept(1,10002000));
    assert(run.accept(run.generation(),10002000));
}

static void testSeekInsideLongFrame(){
    Timeline run(0,0);
    run.cadence(40000000);
    assert(run.accept(1,0));
    run.seekTo(50000);
    run.seeking();
    run.restart();
    auto current=run.generation();
    assert(!run.accept(current,40000));
    assert(!run.accept(current,9000000));
    assert(run.accept(current,120000));
    assert(run.accept(current,160000));
}

static void testSeekQueue(){
    Timeline run(0,0);
    run.request(10000000);
    assert(!run.takeRequest(false));
    auto first=run.takeRequest(true);
    assert(first && *first==10000000);
    run.seekTo(*first);
    run.request(30000000);
    run.request(20000000);
    assert(!run.takeRequest(true));
    run.restart();
    assert(!run.takeRequest(true));
    run.seeking();
    run.restart();
    assert(!run.accept(run.generation(),9960000));
    assert(!run.takeRequest(true));
    assert(run.accept(run.generation(),10030000));
    auto latest=run.takeRequest(true);
    assert(latest && *latest==20000000);
    assert(!run.takeRequest(true));
}
static void testCombinedPause(){
    OutputClock clock;
    assert(clock.transition(false,true,100)==0);
    assert(clock.transition(true,true,3000000100)==0);
    assert(clock.transition(true,false,4000000100)==0);
    assert(clock.stopped());
    assert(clock.transition(false,false,5000000100)==5000000000);
    assert(!clock.stopped());
    assert(clock.transition(false,false,6000000100)==0);
}
static void testDecoderPriority(){
    int pending=1,acquired=0,presented=0;
    bool capacity=true;
    auto queued=[&]{return pending>0&&capacity;};
    auto consume=[&]{
        ++acquired;
        --pending;
        if(acquired==1)++pending;
    };
    auto present=[&]{
        assert(acquired>=2);
        ++presented;
    };
    playbackTurn(queued,consume,present);
    assert(acquired==1 && presented==0);
    playbackTurn(queued,consume,present);
    assert(acquired==2 && presented==1);
    pending=1;
    capacity=false;
    playbackTurn(queued,consume,present);
    assert(acquired==2 && presented==2);
}

static void testResumeAtVisiblePosition(){
    Timeline run(4000000,28000000);
    run.cadence(41708333);
    assert(run.accept(1,11000000));
    run.update(11000000);
    run.presented(10500000);
    run.setPaused(true);
    run.update(11042000);
    assert(run.position()==10500000);
    run.setPaused(false);
    assert(run.takeRequest(true)==10500000);
    run.seekTo(10500000);
    run.seeking();
    run.restart();
    assert(!run.accept(run.generation(),11125000));
    assert(run.accept(run.generation(),10510000));
    run.setPaused(true);
    run.seekTo(20500000);
    run.seeking();
    run.restart();
    assert(run.accept(run.generation(),20521000));
    run.presented(20521000);
    run.setPaused(false);
    assert(!run.takeRequest(true));
    assert(run.position()==20521000);
}
static void testLateSeekRecovery(){
    Timeline state(0,0);
    state.duration(60000000);
    state.cadence(40000000);
    for(int64_t delta:{250000,250001,550000,1200000}){
        state.seekTo(10000000);
        state.seeking();
        state.restart();
        auto generation=state.generation();
        int accepted=0;
        for(int i=0;i<400;++i){
            int64_t pts=10000000+delta+i*40000;
            if(state.accept(generation,pts))++accepted;
        }
        assert(accepted>=398);
        assert(!state.accept(generation-1,30000000));
    }
    state.seekTo(10000000);
    state.seeking();
    state.restart();
    assert(!state.accept(state.generation(),22000000));
    assert(!state.accept(state.generation(),22000000));
    assert(state.accept(state.generation(),10010000));
    state.replace(10000000);
    state.update(10400000);
    assert(state.accept(state.generation(),10400000));
    state.replace(10000000);
    assert(!state.accept(state.generation(),10500000));
    state.request(20000000);
    assert(state.takeRequest(true)==20000000);
}

static void testInterruptedPlayback(){
    Timeline film(0,0);
    assert(!film.prematureEnd());
    film.duration(100000000);
    film.update(30000000);
    assert(film.prematureEnd());
    film.update(99900000);
    assert(!film.prematureEnd());
    Timeline excerpt(1000000,15000000);
    excerpt.duration(100000000);
    excerpt.presented(14900000);
    assert(!excerpt.prematureEnd());
    assert(!playbackStalled(true,false,60000000000LL));
    assert(!playbackStalled(false,true,16000000000LL));
    assert(playbackStalled(false,true,31000000000LL));
    assert(playbackStalled(false,false,16000000000LL));
}

static void testStartup(){
    Startup startup;
    assert(!startup.timedOutWaitingForFormat(1000000000));
    assert(!startup.timedOutWaitingForFormat(5999999999));
    assert(startup.timedOutWaitingForFormat(6000000000));
    Timeline timeline(0,0);
    startup.prepare(timeline,1);
    assert(timeline.paused());
    startup.prepare(timeline,0);
    assert(!timeline.paused());
    timeline.setPaused(true);
    startup.prepare(timeline,-1);
    assert(timeline.paused());
}

static void testDecodeOrder(){
    Timeline run(0,0);
    run.replace(0);
    const auto session=run.generation();
    run.cadence(41708333);
    assert(run.decoded(session,0)==0);
    assert(run.decoded(session,41708)==41708);
    assert(run.decoded(session,83417)==83417);
    assert(!run.decoded(session,41708));
    assert(!run.decoded(session,83416));
    assert(run.decoded(session,62542)==125125);
    assert(!run.decoded(session,62542));
    assert(run.decoded(session,166833)==166833);
    assert(run.decoded(session,104250)==208541);
    assert(run.decoded(session,250250)==250250);
    run.presented(0);
    assert(!run.decoded(session,224000));
    run.seekTo(5000000);
    assert(!run.decoded(session,5000000));
    assert(!run.decoded(session+1,5000000));
    run.seeking();
    run.restart();
    assert(run.decoded(session+1,5000000)==5000000);
    assert(!run.decoded(session+1,4990000));
    for(auto crossing:{119999,120000,120001}){
        Timeline collision(0,240000);
        collision.replace(0);
        collision.cadence(40000000);
        const auto current=collision.generation();
        for(auto time:{0,40000,80000})assert(collision.decoded(current,time)==time);
        assert(collision.decoded(current,60000)==120000);
        auto corrected=collision.decoded(current,crossing);
        assert(corrected&&*corrected>120000&&*corrected<160000);
        assert(!collision.decoded(current,crossing));
        collision.presented(0);
        assert(collision.decoded(current,160000)==160000);
        assert(collision.decoded(current,200000)==200000);
    }
    Timeline bounded(0,120000);
    bounded.cadence(40000000);
    for(auto time:{0,40000,80000})assert(bounded.decoded(1,time)==time);
    assert(!bounded.decoded(1,60000));
    Timeline uneven(0,0);
    uneven.cadence(40000000);
    for(auto time:{10000,50000,150000})assert(uneven.decoded(1,time)==time);
    assert(!uneven.decoded(1,130000));
}

static void testScheduledPosition(){
    Timeline run(0,0);
    run.submit(0,100);
    run.submit(21000,120);
    run.submit(42000,140);
    run.update(480000);
    run.advance(99);
    assert(run.position()==0);
    assert(!run.shown()&&run.pendingOutput());
    run.advance(100);
    assert(run.shown()&&run.position()==0);
    run.update(480000);
    run.advance(119);
    assert(run.position()==0);
    run.advance(120);
    assert(run.position()==21000&&run.pendingOutput());
    run.advance(150);
    assert(run.position()==42000&&!run.pendingOutput());
    run.submit(63000,160);
    run.seekTo(5000000);
    run.advance(170);
    assert(!run.pendingOutput()&&run.position()==5000000&&!run.shown());
}

int main(){
    testScheduledPosition();
    testDecodeOrder();
    testStartup();
    testInterruptedPlayback();
    testLateSeekRecovery();
    testResumeAtVisiblePosition();
    testDecoderPriority();
    testIrregularTimestamps();
    testSeekInsideLongFrame();
    testSeekQueue();
    testCombinedPause();
    testWindow();
    testSeekDiscontinuity();
    testReplaceWhileQueued();
    testSurfaceRecreated();
    testPauseAtEof();
}
