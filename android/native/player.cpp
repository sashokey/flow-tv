#include "display.h"
#include "movie.h"
#include "flow.h"
#include "handoff.h"
#include <chrono>
#include <optional>

extern "C" int av_jni_set_java_vm(void*,void*);
#define API(name) Java_local_flowtv_player_Player_##name

struct Commands {
    std::mutex guard;
    std::condition_variable changed;
    std::atomic<int> ticket{0};
    std::atomic<int> callback{0};
    std::atomic<int> frames{0};
    std::atomic<int64_t> position{0},duration{0},seek{-1};
    std::atomic<int> pause{-1};
    std::atomic<int64_t> audio{0};
    Catalog catalog;
    std::atomic<bool> buffering{true};
    std::atomic<bool> started{false};
    void select(int key){
        std::lock_guard lock(guard);
        outputGate.select(key);
        flow_frame_consumed(false);
        ticket=key;
        callback=key;
        frames=0;
        seek=-1;
        audio=0;
        catalog={};
        pause=-1;
        position=0;
        duration=0;
        buffering=true;
        started=false;
        changed.notify_all();
    }
    void detach(int key){
        std::lock_guard lock(guard);
        if(ticket!=key)return;
        flow_frame_consumed(false);
        ticket=0;
        callback=0;
        outputGate.detach(key);
        changed.notify_all();
    }
    void available(int key){
        std::lock_guard lock(guard);
        if(callback==key){++frames;changed.notify_one();}
    }
    void wait(int key,Ns delay){
        std::unique_lock lock(guard);
        changed.wait_for(lock,std::chrono::nanoseconds(delay),[&]{
            return ticket!=key||pause!=-1||seek!=-1||frames>0;
        });
    }
};
static Commands commands;
static std::mutex playbackOwner;

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm,void*){
    return av_jni_set_java_vm(vm,nullptr)==0?JNI_VERSION_1_6:JNI_ERR;
}
extern "C" JNIEXPORT void JNICALL API(select)(JNIEnv*,jclass,jint key){commands.select(key);}
extern "C" JNIEXPORT void JNICALL API(detach)(JNIEnv*,jclass,jint key){commands.detach(key);}
extern "C" JNIEXPORT void JNICALL API(available)(JNIEnv*,jclass,jint id){commands.available(id);}
extern "C" JNIEXPORT jlong JNICALL API(position)(JNIEnv*,jclass){return commands.position.load();}
extern "C" JNIEXPORT jlong JNICALL API(duration)(JNIEnv*,jclass){return commands.duration.load();}
extern "C" JNIEXPORT jboolean JNICALL API(started)(JNIEnv*,jclass,jint key){
    std::lock_guard lock(commands.guard);
    return commands.ticket==key&&commands.started;
}
extern "C" JNIEXPORT jboolean JNICALL API(buffering)(JNIEnv*,jclass){return commands.buffering.load();}
extern "C" JNIEXPORT void JNICALL API(pause)(JNIEnv*,jclass,jboolean value){
    commands.pause=value?1:0;
    commands.changed.notify_one();
}
extern "C" JNIEXPORT void JNICALL API(seek)(JNIEnv*,jclass,jlong target){
    commands.seek=target;
    commands.changed.notify_one();
}

extern "C" JNIEXPORT jint JNICALL API(menus)(JNIEnv*,jclass){
    std::lock_guard lock(commands.guard);
    return (commands.catalog.chapters.empty()?0:1)|(commands.catalog.audio.empty()?0:2);
}
extern "C" JNIEXPORT jbyteArray JNICALL API(options)(JNIEnv* env,jclass,jboolean chapters){
    std::lock_guard lock(commands.guard);
    const auto& menu=chapters?commands.catalog.chapters:commands.catalog.audio;
    if(menu.size()>INT32_MAX)return env->NewByteArray(0);
    jsize size=jsize(menu.size());
    auto data=env->NewByteArray(size);
    if(data&&size>0)env->SetByteArrayRegion(data,0,size,reinterpret_cast<const jbyte*>(menu.data()));
    return data;
}
extern "C" JNIEXPORT void JNICALL API(audio)(JNIEnv*,jclass,jlong id){
    commands.audio=id;
    commands.changed.notify_one();
}

class PlaybackSession {
    JNIEnv* env;
    jclass activity;
    int key;
    jobject windowMode;
    Ns refreshInterval=0;
    Ns nextSync=0;
    Startup startup;
    Timeline timeline;
    Display view;
    Movie movie;
    std::unique_ptr<Engine> worker;
    std::unique_ptr<Sequence<Engine>> sequence;
    Size size{};
    Rate fps{};
    OutputClock clock;
    Ns ending=0;
    Ns lastActivity=0;
    bool doubled=false;
    bool received=false;
    bool announced=false;
    bool drained=false;
    bool active=true;
    bool preview=false;
    uint64_t batch=0;
    int64_t retainedPts=0;

    bool selected() const{return commands.ticket==key;}
    void pauseMovie(bool paused){
        if(!paused){
            if(!selected())return;
            view.checkStartup();
        }
        movie.pause(paused);
    }
    void startGraph(){
        nextSync=0;
        movie.resetAudioSample();
        worker=std::make_unique<Engine>(fps);
        sequence=std::make_unique<Sequence<Engine>>(fps,*worker,view.scheduled()?2*refreshInterval:0);
    }
    Rate matchDisplayRate(){
        auto type=env->GetObjectClass(windowMode);
        auto method=type?env->GetMethodID(type,"matchDisplayRate","(D)F"):nullptr;
        const auto actual=method?env->CallFloatMethod(windowMode,method,fps.fps()):0.f;
        if(env->ExceptionCheck())env->ExceptionClear();
        Rate refresh=displayRate(double(actual));
        if(!refresh.n)throw std::runtime_error("refresh");
        return refresh;
    }
    void configure(){
        fps=rate(movie.fps);
        if(!fps.n)fps=rate(movie.estimated);
        size=fit(int(movie.width),int(movie.height),view.screen.w,view.screen.h);
        if(!fps.n||size.w<64||size.h<64)throw std::domain_error("format");
        const Rate refresh=matchDisplayRate();
        if(!selected())return;
        view.checkStartup();
        refreshInterval=stamp(1,refresh);
        view.refresh(refreshInterval);
        doubled=target(fps,refresh).n!=0;
        if(doubled){
            timeline.cadence(stamp(1,fps));
            movie.audioDelay(double(audioOffset-2*stamp(1,fps))/1e9);
            startGraph();
        }else movie.audioDelay(0);
        {
            std::lock_guard lock(commands.guard);
            if(!selected())return;
            Startup::prepare(timeline,commands.pause.exchange(-1));
        }
        preview=timeline.paused();
        if(!preview&&commands.seek<0)pauseMovie(false);
        lastActivity=now();
    }
    void startWhenReady(){
        if(fps.n||!movie.loaded||!active)return;
        if((movie.fps>0||movie.estimated>0)&&movie.width>0&&movie.height>0){
            configure();
        }else if(!movie.buffering&&startup.timedOutWaitingForFormat(now())){
            throw std::domain_error("missing video timing");
        }
    }
    void resetGraph(){
        sequence.reset();
        worker.reset();
        view.reset();
        if(doubled)startGraph();
    }
    void seekTo(int64_t target){
        if(!active)return;
        flow_frame_consumed(false);
        auto requested=timeline.seekTo(target);
        batch=timeline.generation();
        pauseMovie(true);
        resetGraph();
        clock=OutputClock{};
        received=false;
        view.discardPending();
        view.rebind(activity,commands);
        {
            std::lock_guard lock(commands.guard);
            if(!selected())return;
            commands.position=requested;
            commands.buffering=true;
        }
        preview=timeline.paused();
        movie.seek(requested);
        if(!timeline.paused())pauseMovie(false);
        lastActivity=now();
    }
    void setPaused(bool value){
        if(value==timeline.paused())return;
        if(value)flow_frame_consumed(false);
        timeline.setPaused(value);
        if(active&&(value||!timeline.hasRequest()))pauseMovie(value);
        if(!value)preview=false;
    }
    void controls(){
        int pause;
        int64_t seek;
        {
            std::lock_guard lock(commands.guard);
            if(!selected())return;
            pause=commands.pause.exchange(-1);
            seek=commands.seek.exchange(-1);
        }
        if(auto track=commands.audio.exchange(0))movie.selectAudio(track);
        if(pause>=0)setPaused(pause==1);
        if(seek>=0)timeline.request(seek);
        if(auto target=timeline.takeRequest(movie.loaded))seekTo(*target);
        Ns resume=clock.transition(timeline.paused(),active&&movie.buffering,now());
        if(resume){
            nextSync=0;
            if(sequence)sequence->resume(resume);
            lastActivity=now();
        }
    }
    bool priming()const{return !timeline.shown()&&!timeline.position();}
    void present(){
        if(sequence&&!clock.stopped()&&!timeline.waiting()&&!timeline.hasRequest()&&selected()&&commands.seek<0)
            if(sequence->show(view,now(),view.postponement(),priming())){
                timeline.submit(sequence->visible(),view.presentation(sequence->deadline()));
            }
    }
    bool canSynchronize()const{
        return active&&sequence&&view.scheduled()&&!clock.stopped()&&!timeline.waiting()&&
               !timeline.hasRequest()&&!movie.buffering;
    }
    void synchronize(){
        if(!canSynchronize()){
            movie.resetAudioSample();
            nextSync=0;
            return;
        }
        const Ns time=now();
        movie.takeAudio([&](Ns start,double audio){
            const bool fresh=time-start<=10000000;
            sequence->synchronize(fresh?audio:0,std::midpoint(start,time),refreshInterval);
            if(!fresh)nextSync=time+30000000;
        });
    }
    void sampleAudio(){
        if(!canSynchronize())return;
        const Ns time=now();
        if(sequence->awaitingAnchor()){
            if(time<nextSync)return;
            nextSync=time+30000000;
        }else{
            if(!sequence->deadline())return;
            constexpr Ns interval=250000000;
            if(!nextSync)nextSync=sequence->deadline()+interval;
            if(time<nextSync)return;
            nextSync=time+interval;
        }
        movie.requestAudio(time);
    }
    void consume(){
        if(!fps.n||commands.frames<=0||timeline.waiting())return;
        if(sequence&&!view.available())return;
        {
            std::lock_guard lock(commands.guard);
            if(!selected()||commands.frames<=0)return;
            --commands.frames;
        }
        Ns arrival=now();
        Ns pts=view.acquire(movie.transfer);
        if(doubled)flow_frame_consumed(selected()&&!timeline.paused()&&commands.seek<0);
        auto position=timeline.decoded(batch,pts/1000);
        if(!position)return;
        received=true;
        lastActivity=arrival;
        if(!selected()||commands.seek>=0||timeline.hasRequest())return;
        if(!doubled){
            view.direct(size);
            preview=false;
        }
        if(doubled){
            auto image=view.retain(size);
            if(image)image->pts=retainedPts;
            retainedPts=*position;
            if(preview){
                sequence->preview(view,view.previewFrame());
                timeline.presented(retainedPts);
                preview=false;
            }
            if(image)sequence->add(image,arrival);
        }
    }
    bool finish(){
        if(active||timeline.paused()||now()<ending||commands.frames>0)return false;
        if(!received)throw std::runtime_error("empty");
        if(!sequence)return true;
        if(!drained){
            auto last=view.finishRead();
            if(last)last->pts=retainedPts;
            sequence->finish(last,now());
            drained=true;
        }
        return !sequence->backlog()&&!timeline.pendingOutput()&&now()-view.presentation(sequence->deadline())>=refreshInterval;
    }
    void announce(jobject firstFrame){
        if(announced||!view.hasPresented()||(sequence&&!timeline.shown()))return;
        announced=true;
        {
            std::lock_guard lock(commands.guard);
            if(selected())commands.started=true;
        }
        auto type=env->GetObjectClass(firstFrame);
        auto run=type?env->GetMethodID(type,"run","()V"):nullptr;
        if(run)env->CallVoidMethod(firstFrame,run);
        if(auto cause=env->ExceptionOccurred()){
            env->ExceptionClear();
            throw cause;
        }
        if(!run)throw std::runtime_error("frame callback");
    }
    void events(){
        timeline.advance(now());
        if(active&&!movie.alive(timeline)){
            active=false;
            ending=now()+3*refreshInterval;
        }
        std::lock_guard lock(commands.guard);
        if(!selected())return;
        if(movie.catalog.changed){
            movie.catalog.changed=false;
            commands.catalog=movie.catalog;
        }
        commands.position=timeline.position();
        commands.duration=timeline.limit();
        commands.buffering=!received||movie.buffering||timeline.waiting();
    }
public:
    PlaybackSession(JNIEnv* jni,jclass owner,int ticket,jobject mode,const VerifiedSource& source,
            int64_t firstFrameDeadline):env(jni),activity(owner),key(ticket),windowMode(mode),
        timeline(source.start,source.end),view(env,firstFrameDeadline){}
    ~PlaybackSession(){
        flow_frame_consumed(false);
        outputGate.detach(key);
    }
    void open(jobject surface,int fd,int64_t resume,const VerifiedSource& source,bool paused,jobject firstFrame,int channels){
        if(!windowMode)throw std::domain_error("refresh");
        source.verify([this]{return selected()&&view.canStart();});
        if(!selected())return;
        timeline.replace(std::max(source.start,resume));
        batch=timeline.generation();
        view.init(surface,activity,key);
        view.setupWarp();
        view.checkStartup();
        movie.openPaused(view.surface,fd,timeline.position(),source,channels);
        if(paused){
            timeline.setPaused(true);
            preview=true;
        }
        lastActivity=now();
        while(selected()){
            view.checkStartup();
            events();
            startWhenReady();
            if(!selected())break;
            if(fps.n)controls();
            synchronize();
            playbackTurn([&]{
                return commands.frames>0&&!timeline.waiting()&&(!sequence||view.available());
            },[&]{consume();},[&]{present();});
            sampleAudio();
            announce(firstFrame);
            if(finish()){
                if(source.remote()&&timeline.prematureEnd())throw InterruptedStream{};
                break;
            }
            if(playbackStalled(timeline.paused(),active&&movie.buffering,now()-lastActivity))
                throw InterruptedStream{};
            Ns delay=sequence&&!clock.stopped()?std::clamp<Ns>(sequence->next(priming())-now(),500000,6000000):6000000;
            if(!fps.n||(commands.frames>0&&(timeline.waiting()||(sequence&&!view.available()))))
                std::this_thread::sleep_for(std::chrono::milliseconds(1));
            else commands.wait(key,delay);
        }
        timeline.close();
    }
};

extern "C" JNIEXPORT jint JNICALL API(play)(JNIEnv* env,jclass activity,jint key,jobject surface,
        jint fd,jobject mode,jlong start,jobject remote,jboolean paused,jlong firstFrameDeadline,jobject firstFrame,jint channels){
    std::lock_guard lock(playbackOwner);
    if(key!=commands.ticket)return 0;
    try{
        VerifiedSource source(env,remote);
        PlaybackSession session(env,activity,key,mode,source,firstFrameDeadline);
        session.open(surface,fd,start,source,paused,firstFrame,channels);
        return 0;
    } catch(jthrowable cause){env->Throw(cause);return 1;}
      catch(const InterruptedStream&){return remote?3:1;}
      catch(const std::domain_error&){return 2;}
      catch(...){return 1;}
}
