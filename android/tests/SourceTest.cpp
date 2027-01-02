#include "../native/movie.h"
#include "../native/foreign.h"
#include <algorithm>
#include <cassert>
#include <map>
#include <libavutil/error.h>

struct AVDictionary {
    std::map<std::string,std::string> options;
};

namespace {
constexpr int block=65536;
const std::string tag(64,'a');
const std::string uri="https://127.0.0.1:8443/movie";
enum class Fault { None, Open, Body, ShortEof, EmptyEof, Empty, Length, Digest, Cancel, Option, Unused, Burst, Pause };
struct Requests {
    Fault fault=Fault::None;
    int error=0;
    bool persistent=false;
    bool selected=true;
    int opened=0;
    int closed=0;
    int hashed=0;
    int waiting=0;
    std::string failure;
    std::vector<int64_t> offsets;
    bool disrupted()const{
        return offsets.size()==3 || (persistent && offsets.size()>3);
    }
};
Requests calls;
}

extern "C" int av_dict_set(AVDictionary** options,const char* key,const char* value,int) {
    if(calls.fault==Fault::Option&&std::string_view(key)=="tls_verify")return AVERROR(ENOMEM);
    if(!*options)*options=new AVDictionary;
    (*options)->options[key]=value;
    return 0;
}

extern "C" int av_dict_set_int(AVDictionary** options,const char* key,int64_t value,int flags) {
    return av_dict_set(options,key,std::to_string(value).c_str(),flags);
}

extern "C" void av_dict_free(AVDictionary** options) {
    delete *options;
    *options=nullptr;
}

extern "C" int avio_open2(AVIOContext** io,const char* url,int flags,
        const AVIOInterruptCB* interrupt,AVDictionary** options) {
    assert(url==uri && flags==AVIO_FLAG_READ && *options);
    const auto& values=(*options)->options;
    auto offset=std::stoll(values.at("offset"));
    calls.offsets.push_back(offset);
    assert(values.at("headers")=="If-Match: \""+tag+"\"\r\n");
    assert(values.at("ca_file")=="sender.pem" && values.at("tls_verify")=="1");
    assert(values.at("max_redirects")=="0" && values.at("seekable")=="1");
    assert(values.at("timeout")=="6000000");
    assert(std::stoll(values.at("end_offset"))==offset+block);
    if(calls.fault!=Fault::Unused)av_dict_free(options);
    if(calls.fault==Fault::Burst && calls.offsets.size()>=3 && calls.offsets.size()<=7)
        return AVERROR_HTTP_SERVER_ERROR;
    if(calls.disrupted()){
        if(calls.fault==Fault::Pause)return AVERROR(ECONNRESET);
        if(calls.fault==Fault::Open)return calls.error;
        if(calls.fault==Fault::Cancel){
            calls.selected=false;
            assert(interrupt && interrupt->callback(interrupt->opaque));
            return AVERROR_EXIT;
        }
    }
    *io=new AVIOContext{};
    ++calls.opened;
    return 0;
}

extern "C" int avio_close(AVIOContext* io) {
    ++calls.closed;
    delete io;
    return 0;
}

extern "C" int64_t avio_size(AVIOContext*) {
    return calls.fault==Fault::Length&&calls.disrupted() ? 7*block : 6*block;
}

extern "C" int avio_read(AVIOContext* io,unsigned char* data,int count) {
    assert(count==block);
    if(calls.fault==Fault::Body&&calls.disrupted()){
        io->error=calls.error;
        return block/4;
    }
    if(calls.disrupted()){
        if(calls.fault==Fault::ShortEof||calls.fault==Fault::EmptyEof){
            io->eof_reached=1;
            return calls.fault==Fault::ShortEof?block/4:0;
        }
        if(calls.fault==Fault::Empty)return AVERROR_EOF;
    }
    auto bytes=foreignBuffer(data,block);
    std::fill(bytes.begin(),bytes.end(),uint8_t{7});
    return block;
}

extern "C" unsigned char* SHA256(const unsigned char* data,size_t count,unsigned char* digest) {
    assert(count==block && *data==7);
    ++calls.hashed;
    auto result=foreignBuffer(digest,32);
    std::fill(result.begin(),result.end(),calls.fault==Fault::Digest&&calls.disrupted()?uint8_t{1}:uint8_t{0});
    return digest;
}

struct mpv_handle {
    std::map<std::string,std::string> options;
};

static mpv_handle player;

extern "C" mpv_handle* mpv_create(){
    player.options.clear();
    return &player;
}

extern "C" void mpv_terminate_destroy(mpv_handle*){}
extern "C" int mpv_initialize(mpv_handle*){return 0;}
extern "C" int mpv_observe_property(mpv_handle*,uint64_t,const char*,mpv_format){return 0;}
extern "C" int mpv_command(mpv_handle*,const char**){return 0;}
extern "C" int mpv_set_option_string(mpv_handle* handle,const char* name,const char* value){
    handle->options[name]=value;
    return 0;
}

static bool survivesNetworkSlowdown(){
    VerifiedSource source(nullptr,nullptr);
    source.url=uri;
    source.ca="sender.pem";
    source.sha=tag;
    Movie movie;
    movie.openPaused(nullptr,-1,0,source,8);
    const auto& options=player.options;
    assert(options.at("audio-channels")=="7.1,5.1,stereo");
    assert(options.at("cache")=="yes"&&options.at("cache-pause-initial")=="yes");
    const auto& limit=options.at("demuxer-max-bytes");
    assert(limit.ends_with("MiB"));
    const auto capacity=std::stoll(limit)*1024*1024;
    assert(capacity<=80*1024*1024);
    constexpr int64_t playback=23000000/8;
    constexpr int64_t incoming=6600000/8;
    const auto ready=std::stod(options.at("cache-pause-wait"));
    assert(ready>0&&ready<=6.5);
    int64_t reserve=std::min<int64_t>(capacity,std::stoll(options.at("cache-secs"))*playback);
    for(int second=0;second<14;++second){
        reserve+=incoming-playback;
        if(reserve<=0)return false;
    }
    return true;
}

static bool verify(Fault fault,int error=0,bool persistent=false) {
    calls=Requests{};
    calls.fault=fault;
    calls.error=error;
    calls.persistent=persistent;
    VerifiedSource source(nullptr,nullptr);
    source.url=uri;
    source.ca="sender.pem";
    source.sha=tag;
    source.length=6*block;
    for(int i=0;i<6;++i)source.proof+=(i ? "," : "")+std::to_string(i*block)+"_"+std::string(64,'0');
    try{
        source.verify([]{
            if(calls.fault==Fault::Pause && calls.offsets.size()==3 && ++calls.waiting==2)
                calls.selected=false;
            return calls.selected;
        });
    }catch(const std::runtime_error& failure){
        calls.failure=failure.what();
        assert(calls.opened==calls.closed);
        return false;
    }
    assert(calls.opened==calls.closed && calls.hashed==6);
    return true;
}

static void catalogTest(){
    Catalog catalog;
    char time[]="time",title[]="title",label[]="A\tB\nC",type[]="type",audio[]="audio",id[]="id",selected[]="selected";
    std::array<char*,4> keys{time,title,type,selected};
    std::array<mpv_node,4> values{};
    values[0].format=MPV_FORMAT_DOUBLE;
    values[0].u.double_=3723.125;
    values[1].format=MPV_FORMAT_STRING;
    values[1].u.string=label;
    mpv_node_list row{4,values.data(),keys.data()};
    mpv_node map{};
    map.format=MPV_FORMAT_NODE_MAP;
    map.u.list=&row;
    mpv_node_list records{1,&map,nullptr};
    mpv_node list{};
    list.format=MPV_FORMAT_NODE_ARRAY;
    list.u.list=&records;
    catalog.read(true,&list);
    assert(catalog.chapters=="3723125000\t0\tA B C\n");
    catalog.read(false,&list);
    assert(catalog.audio.empty());
    keys[0]=id;
    values[0].format=MPV_FORMAT_INT64;
    values[0].u.int64=7;
    values[2].format=MPV_FORMAT_STRING;
    values[2].u.string=audio;
    values[3].format=MPV_FORMAT_FLAG;
    values[3].u.flag=1;
    catalog.read(false,&list);
    assert(catalog.audio=="7\t1\tA B C\n");
    catalog.read(true,nullptr);
    assert(catalog.chapters.empty());
}

int main() {
    catalogTest();
    if(!survivesNetworkSlowdown())return 16;
    const std::vector<int64_t> normal{0,block,2*block,3*block,4*block,5*block};
    const std::vector<int64_t> recovered{0,block,2*block,2*block,3*block,4*block,5*block};
    if(!verify(Fault::None)||calls.offsets!=normal)return 1;
    if(!verify(Fault::Open,AVERROR_EOF)||calls.offsets!=recovered)return 2;
    if(!verify(Fault::Body,AVERROR(EIO))||calls.offsets!=recovered)return 3;
    if(!verify(Fault::Open,AVERROR_HTTP_SERVER_ERROR)||calls.offsets!=recovered)return 4;
    if(!verify(Fault::Open,AVERROR(ETIMEDOUT))||calls.offsets!=recovered)return 5;
    for(auto fault:{Fault::ShortEof,Fault::EmptyEof,Fault::Empty})
        if(!verify(fault)||calls.offsets!=recovered)return 12;
    for(int status:{AVERROR(EIO),AVERROR_EXIT,AVERROR_INVALIDDATA,AVERROR_HTTP_FORBIDDEN,
                    AVERROR_HTTP_UNAUTHORIZED,AVERROR_HTTP_OTHER_4XX})
        if(verify(Fault::Open,status)||calls.offsets.size()!=3)return 6;
    for(auto fault:{Fault::Digest,Fault::Length,Fault::Cancel})
        if(verify(fault)||calls.offsets.size()!=3)return 7;
    if(verify(Fault::Body,AVERROR_INVALIDDATA)||calls.offsets.size()!=3)return 8;
    if(verify(Fault::Option)||!calls.offsets.empty())return 9;
    if(verify(Fault::Unused)||calls.offsets.size()!=1)return 10;
    if(verify(Fault::Pause)||calls.waiting!=2||calls.offsets.size()!=3||
       calls.failure!="verification interrupted")return 13;
    const std::vector<int64_t> exhausted{0,block,2*block,2*block,2*block,2*block,2*block,2*block};
    auto continued=exhausted;
    continued.insert(continued.end(),{3*block,4*block,5*block});
    const auto start=std::chrono::steady_clock::now();
    if(!verify(Fault::Burst)||calls.offsets!=continued)return 14;
    if(std::chrono::steady_clock::now()-start<std::chrono::seconds(5))return 15;
    if(verify(Fault::Open,AVERROR(ECONNRESET),true)||calls.offsets!=exhausted||
       calls.failure!="range unavailable")return 11;
}
