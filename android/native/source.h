#pragma once
#include <jni.h>
#include <algorithm>
#include <array>
#include <cerrno>
#include <charconv>
#include <chrono>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
extern "C" {
#include <libavformat/avio.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <openssl/sha.h>
}

class VerifiedSource {
    static constexpr int sampleSize=65536;

    static bool transient(int status){
        return status==AVERROR_EOF||status==AVERROR_HTTP_SERVER_ERROR||
            status==AVERROR_HTTP_TOO_MANY_REQUESTS||status==AVERROR(ETIMEDOUT)||
            status==AVERROR(ECONNRESET)||status==AVERROR(ECONNREFUSED)||
            status==AVERROR(ECONNABORTED)||status==AVERROR(EPIPE)||
            status==AVERROR(ENETDOWN)||status==AVERROR(ENETUNREACH)||
            status==AVERROR(EHOSTUNREACH)||status==AVERROR(EAGAIN);
    }

    template<class Alive> class Verification {
        using Clock=std::chrono::steady_clock;
        Alive& alive;
        const Clock::time_point retryDeadline=Clock::now()+std::chrono::seconds(45);
        bool repeating=false;
        static int interrupt(void* context){
            auto& current=*static_cast<Verification*>(context);
            return !current.alive()||(current.repeating&&Clock::now()>=current.retryDeadline);
        }
    public:
        explicit Verification(Alive& selected):alive(selected){}
        AVIOInterruptCB callback{interrupt,this};
        void check(bool retrying){
            repeating=retrying;
            if(interrupt(this))throw std::runtime_error("verification interrupted");
        }
        void retry(size_t attempt){
            constexpr std::array delays{250,500,1000,2000,2000};
            if(attempt>=delays.size())throw std::runtime_error("range unavailable");
            auto next=Clock::now()+std::chrono::milliseconds(delays.at(attempt));
            while(Clock::now()<next){
                check(true);
                std::this_thread::sleep_until(std::min(next,Clock::now()+std::chrono::milliseconds(20)));
            }
        }
    };

    static std::string get(JNIEnv* env,jobject spec,jclass type,const char* key){
        auto field=env->GetFieldID(type,key,"Ljava/lang/String;");
        auto obj=static_cast<jstring>(env->GetObjectField(spec,field));
        if(!obj)throw std::runtime_error("source");
        const char* data=env->GetStringUTFChars(obj,nullptr);
        if(!data)throw std::runtime_error("source");
        std::string value(data);
        env->ReleaseStringUTFChars(obj,data);
        env->DeleteLocalRef(obj);
        return value;
    }
    bool sample(int64_t from,const std::string& expected,const AVIOInterruptCB& interrupt)const{
        AVIOContext* io=nullptr;
        AVDictionary* options=nullptr;
        auto fields=headers()+"\r\n";
        if(av_dict_set(&options,"ca_file",ca.c_str(),0)<0||
            av_dict_set(&options,"tls_verify","1",0)<0||
            av_dict_set(&options,"timeout","6000000",0)<0||
            av_dict_set(&options,"headers",fields.c_str(),0)<0||
            av_dict_set_int(&options,"offset",from,0)<0||
            av_dict_set_int(&options,"end_offset",from+sampleSize,0)<0||
            av_dict_set(&options,"seekable","1",0)<0||
            av_dict_set(&options,"max_redirects","0",0)<0){
            av_dict_free(&options);
            throw std::runtime_error("range options");
        }
        int status=avio_open2(&io,url.c_str(),AVIO_FLAG_READ,&interrupt,&options);
        bool unused=options!=nullptr;
        av_dict_free(&options);
        if(status<0){
            if(status==AVERROR_EXIT)throw std::runtime_error("verification interrupted");
            if(transient(status))return false;
            throw std::runtime_error("https");
        }
        std::unique_ptr<AVIOContext,decltype(&avio_close)> file(io,avio_close);
        if(unused||!io||avio_size(io)!=length)throw std::runtime_error("range");
        std::vector<uint8_t> data(sampleSize);
        int count=avio_read(io,data.data(),sampleSize);
        if(count!=sampleSize){
            int error=count<0?count:io->error;
            if(error==AVERROR_EXIT)throw std::runtime_error("verification interrupted");
            if(transient(error)||error==AVERROR(EIO)||(!error&&io->eof_reached))return false;
            throw std::runtime_error("range");
        }
        std::array<unsigned char,32> digest{};
        if(!SHA256(data.data(),data.size(),digest.data()))throw std::runtime_error("digest");
        constexpr std::string_view digits="0123456789abcdef";
        std::string hex;
        hex.reserve(64);
        for(auto byte:digest){
            hex.push_back(digits[byte>>4]);
            hex.push_back(digits[byte&15]);
        }
        if(expected!=hex)throw std::runtime_error("mismatch");
        return true;
    }
public:
    std::string url,sha,ca,proof;
    int64_t start=0,end=0,length=0;
    bool remote()const{return !url.empty();}
    std::string headers()const{return "If-Match: \""+sha+"\"";}

    VerifiedSource(JNIEnv* env,jobject spec){
        if(!spec)return;
        auto type=env->GetObjectClass(spec);
        auto number=[&](const char* key){return env->GetLongField(spec,env->GetFieldID(type,key,"J"));};
        start=number("start");
        end=number("end");
        length=number("length");
        url=get(env,spec,type,"url");
        sha=get(env,spec,type,"sha");
        ca=get(env,spec,type,"ca");
        proof=get(env,spec,type,"proof");
        if(!url.starts_with("https://")||length<6*sampleSize||sha.size()!=64||ca.empty())
            throw std::runtime_error("source");
    }

    template<class Alive> void verify(Alive alive)const{
        if(!remote())return;
        Verification<Alive> verification(alive);
        std::istringstream input(proof);
        std::string chunk;
        int64_t next=0;
        int verified=0;
        while(std::getline(input,chunk,',')){
            auto middle=chunk.find('_');
            if(middle==std::string::npos||++verified>6)throw std::runtime_error("source");
            int64_t from=0;
            const char* endOffset=&chunk.at(middle);
            auto [last,error]=std::from_chars(chunk.data(),endOffset,from);
            if(error!=std::errc{}||last!=endOffset||from<next||from>length-sampleSize)
                throw std::runtime_error("offset");
            const auto expected=chunk.substr(middle+1);
            for(size_t attempt=0;;++attempt){
                verification.check(attempt>0);
                if(sample(from,expected,verification.callback))break;
                verification.retry(attempt);
            }
            next=from+sampleSize;
        }
        if(verified!=6)throw std::runtime_error("samples");
        verification.check(false);
    }
};
