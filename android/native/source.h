#pragma once
#include <jni.h>
#include <array>
#include <charconv>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
extern "C" {
#include <libavformat/avio.h>
#include <libavutil/dict.h>
#include <openssl/sha.h>
}

class VerifiedSource {
    static constexpr int sampleSize=65536;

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
    void sample(int64_t from,const std::string& expected)const{
        AVIOContext* io=nullptr;
        AVDictionary* options=nullptr;
        av_dict_set(&options,"ca_file",ca.c_str(),0);
        av_dict_set(&options,"tls_verify","1",0);
        av_dict_set(&options,"timeout","6000000",0);
        av_dict_set(&options,"headers",(headers()+"\r\n").c_str(),0);
        av_dict_set_int(&options,"offset",from,0);
        av_dict_set_int(&options,"end_offset",from+sampleSize,0);
        av_dict_set(&options,"seekable","1",0);
        av_dict_set(&options,"max_redirects","0",0);
        int status=avio_open2(&io,url.c_str(),AVIO_FLAG_READ,nullptr,&options);
        av_dict_free(&options);
        if(status<0)throw std::runtime_error("https");
        std::unique_ptr<AVIOContext,decltype(&avio_close)> file(io,avio_close);
        std::vector<uint8_t> data(sampleSize);
        if(avio_size(io)!=length||avio_read(io,data.data(),sampleSize)!=sampleSize)throw std::runtime_error("range");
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
        std::istringstream input(proof);
        std::string chunk;
        int64_t next=0;
        int verified=0;
        while(std::getline(input,chunk,',')){
            auto middle=chunk.find('_');
            if(!alive()||middle==std::string::npos||++verified>6)throw std::runtime_error("source");
            int64_t from=0;
            const char* endOffset=&chunk.at(middle);
            auto [last,error]=std::from_chars(chunk.data(),endOffset,from);
            if(error!=std::errc{}||last!=endOffset||from<next||from>length-sampleSize)
                throw std::runtime_error("offset");
            sample(from,chunk.substr(middle+1));
            next=from+sampleSize;
        }
        if(verified!=6)throw std::runtime_error("samples");
    }
};
