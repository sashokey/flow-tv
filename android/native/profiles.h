#pragma once
#include "timing.h"
#include <string>
#include <array>

inline constexpr int threads=4;
inline constexpr int queueDepth=12;
inline constexpr Ns audioOffset=480000000;
inline constexpr Ns submissionLead=36000000;

inline std::array<std::string,3> profileOptions(Rate dst) {
    return {
        "{pel:2,gpu:0,full:true,scale:{up:0},rc:true,fast:2}",
        "{block:{w:16,h:16,overlap:0},exact:true,fast:2,vectors:3,"
        "main:{search:{type:2,distance:-4,coarse:{type:2,distance:-6,width:1050,"
        "satd:false,bad:{sad:1000,range:0}}},penalty:{lambda:10,plevel:1.5}},refine:[]}",
        "{rate:{num:"+std::to_string(dst.n)+",den:"+std::to_string(dst.d)+
        ",abs:true},algo:23,fast:2,fast_gpu:true,api:0,gpuid:-1,gpu_qn:2,"
        "scene:{mode:0,blend:false,force13:false,luma:1.5,limits:{blocks:20,blocks13:0,"
        "ignore:4,zero:0,m1:1600,m2:2800,scene:2080801}},mask:{cover:80,area:0,"
        "still:false,peel:false,area_sharp:1.0,area_blend:0.4},dedup:0,block:false}"
    };
}
