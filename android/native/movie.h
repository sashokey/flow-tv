#pragma once
#include "source.h"
#include "catalog.h"
#include "color.h"
#include "playback.h"
#include <mpv/client.h>
#include <cmath>
#include <string_view>

class Movie {
    mpv_handle* mp=mpv_create();
    int64_t audioRequest=0;
    std::optional<double> audioReply;
    void receiveAudio(const mpv_event& event){
        if(!audioRequest||event.reply_userdata!=uint64_t(audioRequest))return;
        const auto* data=static_cast<const mpv_event_property*>(event.data);
        audioReply=event.error>=0&&data&&data->format==MPV_FORMAT_DOUBLE&&data->data
            ?*static_cast<double*>(data->data):0.0;
    }

    void option(const char* key,const std::string& value){
        if(mpv_set_option_string(mp,key,value.c_str())<0)throw std::runtime_error("mpv_option");
    }
    void networkOptions(const VerifiedSource& source){
        option("demuxer-readahead-secs","4");
        option("cache-secs","24");
        option("cache-pause-initial","yes");
        option("cache-pause-wait","6.5");
        option("tls-verify","yes");
        option("tls-ca-file",source.ca);
        option("network-timeout","6");
        option("http-header-fields",source.headers());
        option("stream-lavf-o","seekable=1,request_size=4194304,initial_request_size=262144,"
                "multiple_requests=1,max_redirects=0,reconnect=1,reconnect_on_network_error=1,"
                "reconnect_on_http_error=5xx,reconnect_max_retries=3,reconnect_delay_total_max=7");
    }
    static std::string seconds(int64_t us){return std::to_string(double(us)/1000000.0);}
    static void setNumber(mpv_event_property& item,double& dest){
        if(item.format==MPV_FORMAT_DOUBLE&&item.data)dest=*static_cast<double*>(item.data);
    }
    void property(mpv_event& event,Timeline& time){
        auto& item=*static_cast<mpv_event_property*>(event.data);
        switch(event.reply_userdata){
            case 1:setNumber(item,position);time.update(std::llround(position*1e6));break;
            case 2:setNumber(item,duration);time.duration(std::llround(duration*1e6));break;
            case 3:setNumber(item,fps);break;
            case 4:setNumber(item,estimated);break;
            case 5:setNumber(item,width);break;
            case 6:setNumber(item,height);break;
            case 7:if(item.format==MPV_FORMAT_FLAG&&item.data)buffering=*static_cast<int*>(item.data);break;
            case 9:
            case 10:
                catalog.read(event.reply_userdata==9,item.format==MPV_FORMAT_NODE?
                             static_cast<const mpv_node*>(item.data):nullptr);
                break;
            case 8:{
                const char* gamma=item.format==MPV_FORMAT_STRING&&item.data?*static_cast<char**>(item.data):nullptr;
                transfer=gamma?streamTransfer(gamma):Transfer::SDR;
                break;
            }
        }
    }
public:
    Catalog catalog;
    double position=0,duration=0,fps=0,estimated=0,width=0,height=0;
    bool buffering=false,loaded=false;
    Transfer transfer=Transfer::SDR;
    ~Movie(){if(mp)mpv_terminate_destroy(mp);}
    void openPaused(jobject surface,int fd,int64_t from,const VerifiedSource& source,int channels){
        if(!mp)throw std::runtime_error("mpv_create");
        option("config","no");
        option("terminal","no");
        option("msg-level","all=no");
        option("vo","mediacodec_embed");
        option("hwdec","mediacodec");
        option("hwdec-codecs","all");
        option("wid",std::to_string(reinterpret_cast<intptr_t>(surface)));
        option("ao","audiotrack,aaudio");
        option("audio-channels",channels>=8?"7.1,5.1,stereo":channels>=6?"5.1,stereo":"stereo");
        option("sid","no");
        option("osd-level","0");
        option("interpolation","no");
        option("cache",source.remote()?"yes":"no");
        option("demuxer-max-bytes",source.remote()?"80MiB":"16MiB");
        option("vd-lavc-o","delay_flush=1");
        option("framedrop","no");
        option("hr-seek","yes");
        option("hr-seek-framedrop","no");
        option("loop-playlist","no");
        option("loop-file","no");
        option("autoload-files","no");
        option("access-references","no");
        option("ordered-chapters","no");
        option("cache-on-disk","no");
        option("resume-playback","no");
        option("audio-delay","0.480");
        option("pause","yes");
        if(from>0)option("start",seconds(from));
        if(source.end>0)option("end",seconds(source.end));
        if(source.remote())networkOptions(source);
        if(mpv_initialize(mp)<0)throw std::runtime_error("mpv_init");
        uint64_t id=1;
        for(auto name:{"time-pos","duration","container-fps","estimated-vf-fps","width","height"}){
            if(mpv_observe_property(mp,id++,name,MPV_FORMAT_DOUBLE)<0)throw std::runtime_error("property");
        }
        if(mpv_observe_property(mp,7,"paused-for-cache",MPV_FORMAT_FLAG)<0)throw std::runtime_error("property");
        if(mpv_observe_property(mp,8,"video-params/gamma",MPV_FORMAT_STRING)<0)throw std::runtime_error("property");
        if(mpv_observe_property(mp,9,"chapter-list",MPV_FORMAT_NODE)<0||
           mpv_observe_property(mp,10,"track-list",MPV_FORMAT_NODE)<0)throw std::runtime_error("catalog");
        auto path=source.remote()?source.url:"fd://"+std::to_string(fd);
        const char* cmd[]={"loadfile",path.c_str(),"replace",nullptr};
        if(mpv_command(mp,cmd)<0)throw std::runtime_error("mpv_load");
    }
    void resetAudioSample(){
        audioRequest=0;
        audioReply.reset();
    }
    void requestAudio(int64_t start){
        resetAudioSample();
        if(mpv_get_property_async(mp,uint64_t(start),"audio-pts",MPV_FORMAT_DOUBLE)>=0)
            audioRequest=start;
    }
    template<class Receive> void takeAudio(Receive receive){
        if(!audioReply)return;
        receive(audioRequest,*audioReply);
        resetAudioSample();
    }
    void selectAudio(int64_t id){
        if(id>0)mpv_set_property_async(mp,0,"aid",MPV_FORMAT_INT64,&id);
    }
    void audioDelay(double value){
        if(mpv_set_property(mp,"audio-delay",MPV_FORMAT_DOUBLE,&value)<0)throw std::runtime_error("delay");
    }
    void pause(bool paused){
        int flag=paused;
        if(mpv_set_property(mp,"pause",MPV_FORMAT_FLAG,&flag)<0)throw std::runtime_error("pause");
    }
    void seek(int64_t target){
        auto value=seconds(target);
        const char* cmd[]={"seek",value.c_str(),"absolute+exact",nullptr};
        if(mpv_command(mp,cmd)<0)throw std::runtime_error("seek");
    }
    bool alive(Timeline& timeline){
        for(;;){
            auto event=mpv_wait_event(mp,0);
            switch(event->event_id){
                case MPV_EVENT_NONE:return true;
                case MPV_EVENT_PROPERTY_CHANGE:property(*event,timeline);break;
                case MPV_EVENT_FILE_LOADED:loaded=true;break;
                case MPV_EVENT_SEEK:timeline.seeking();break;
                case MPV_EVENT_PLAYBACK_RESTART:timeline.restart();break;
                case MPV_EVENT_END_FILE:{
                    auto* end=static_cast<mpv_event_end_file*>(event->data);
                    if(end && end->reason==MPV_END_FILE_REASON_ERROR && end->error==MPV_ERROR_LOADING_FAILED)
                        throw InterruptedStream{};
                    if(!end||end->reason!=MPV_END_FILE_REASON_EOF)throw std::runtime_error("mpv_end");
                    return false;
                }
                case MPV_EVENT_SHUTDOWN:throw std::runtime_error("mpv_shutdown");
                case MPV_EVENT_GET_PROPERTY_REPLY:receiveAudio(*event);break;
                case MPV_EVENT_LOG_MESSAGE:
                case MPV_EVENT_SET_PROPERTY_REPLY:
                case MPV_EVENT_COMMAND_REPLY:
                case MPV_EVENT_START_FILE:
                case MPV_EVENT_IDLE:
                case MPV_EVENT_TICK:
                case MPV_EVENT_CLIENT_MESSAGE:
                case MPV_EVENT_VIDEO_RECONFIG:
                case MPV_EVENT_AUDIO_RECONFIG:
                case MPV_EVENT_QUEUE_OVERFLOW:
                case MPV_EVENT_HOOK:
                    break;
            }
        }
    }
};
