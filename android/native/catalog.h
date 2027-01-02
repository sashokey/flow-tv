#pragma once
#include "foreign.h"
#include <mpv/client.h>
#include <algorithm>
#include <cmath>
#include <string>
#include <string_view>

class Catalog {
    static const mpv_node* field(const mpv_node& item,std::string_view key){
        if(item.format!=MPV_FORMAT_NODE_MAP||!item.u.list||item.u.list->num<=0)return nullptr;
        const auto count=size_t(item.u.list->num);
        auto keys=foreignBuffer(item.u.list->keys,count);
        auto values=foreignBuffer(item.u.list->values,count);
        for(size_t i=0;i<keys.size()&&i<values.size();++i)
            if(keys[i]&&key==keys[i])return &values[i];
        return nullptr;
    }
    static std::string text(const mpv_node& item,std::string_view key){
        auto* value=field(item,key);
        if(!value||value->format!=MPV_FORMAT_STRING||!value->u.string)return {};
        std::string label(value->u.string);
        for(char& c:label)if(static_cast<unsigned char>(c)<32)c=' ';
        return label;
    }
    static void append(std::string& list,int64_t id,bool selected,const std::string& label){
        list+=std::to_string(id)+(selected?"\t1\t":"\t0\t")+label+"\n";
    }
public:
    std::string chapters,audio;
    bool changed=false;
    void read(bool chapter,const mpv_node* node){
        auto& list=chapter?chapters:audio;
        list.clear();
        changed=true;
        if(!node||node->format!=MPV_FORMAT_NODE_ARRAY||!node->u.list||node->u.list->num<=0)return;
        for(const auto& item:foreignBuffer(node->u.list->values,size_t(node->u.list->num))){
            if(chapter){
                auto* time=field(item,"time");
                if(!time||time->format!=MPV_FORMAT_DOUBLE||!std::isfinite(time->u.double_)||
                   time->u.double_<0||time->u.double_>9e12)continue;
                append(list,std::llround(time->u.double_*1e6),false,text(item,"title"));
            }else if(text(item,"type")=="audio"){
                auto* id=field(item,"id");
                if(!id||id->format!=MPV_FORMAT_INT64||id->u.int64<=0)continue;
                auto* selected=field(item,"selected");
                std::string label;
                for(auto name:{"lang","title","codec"}){
                    auto part=text(item,name);
                    if(part.empty())continue;
                    if(!label.empty())label+=" · ";
                    label+=part;
                }
                append(list,id->u.int64,selected&&selected->format==MPV_FORMAT_FLAG&&selected->u.flag,label);
            }
        }
    }
};
