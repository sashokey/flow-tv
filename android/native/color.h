#pragma once
#include <android/data_space.h>
#include <string>
#include <string_view>

enum class Transfer { SDR=0, PQ=1, HLG=2 };

inline Transfer streamTransfer(std::string_view gamma){
    if(gamma=="pq")return Transfer::PQ;
    if(gamma=="hlg")return Transfer::HLG;
    return Transfer::SDR;
}

inline Transfer frameTransfer(int space,Transfer stream){
    switch(space&ADATASPACE_TRANSFER_MASK){
        case ADATASPACE_TRANSFER_ST2084:return Transfer::PQ;
        case ADATASPACE_TRANSFER_HLG:return Transfer::HLG;
        case ADATASPACE_TRANSFER_UNSPECIFIED:return stream;
        default:return Transfer::SDR;
    }
}

inline std::string movieBody(bool retain){
    std::string source=R"(
uniform mat4 tr;
uniform int transfer;
const int PQ=1;
const int HLG=2;
in vec2 uv;
out vec4 color;

vec3 pqNits(vec3 code){
    vec3 power=pow(clamp(code,0.,1.),vec3(32./2523.));
    vec3 ratio=max(power-3424./4096.,0.)/(2413./128.-2392./128.*power);
    return 10000.*pow(ratio,vec3(16384./2610.));
}

vec3 hlgNits(vec3 code){
    const float a=.17883277;
    const float b=.28466892;
    const float c=.55991073;
    vec3 signal=clamp(code,0.,1.);
    vec3 scene=mix(signal*signal/3.,(exp((signal-c)/a)+b)/12.,greaterThan(signal,vec3(.5)));
    float luminance=dot(scene,vec3(.2627,.6780,.0593));
    return 1000.*scene*pow(luminance,.2);
}

vec3 toSDR(vec3 wide){
    vec3 rgb=vec3(dot(wide,vec3(1.660491,-.587641,-.072850)),
                  dot(wide,vec3(-.124550,1.132900,-.008350)),
                  dot(wide,vec3(-.018151,-.100579,1.118730)));
    float peak=max(rgb.r,max(rgb.g,rgb.b));
    return pow(max(rgb,0.)/(100.+peak),vec3(1./2.4));
}

void main(){
)";
    source+=retain?"    vec2 p=vec2(uv.x,1.-uv.y);\n":"    vec2 p=uv;\n";
    source+=R"(    vec3 rgb=texture(movie,(tr*vec4(p,0.,1.)).xy).rgb;
    if(transfer==PQ)rgb=toSDR(pqNits(rgb));
    else if(transfer==HLG)rgb=toSDR(hlgNits(rgb));
)";
    source+=retain?R"(    color=vec4(dot(rgb,vec3(.182586,.614231,.062007))+16./255.,
               dot(rgb,vec3(-.100644,-.338572,.439216))+128./255.,
               dot(rgb,vec3(.439216,-.398942,-.040274))+128./255.,1.);
})":"    color=vec4(rgb,1.);\n}";
    return source;
}

inline std::string movieShader(bool retain){
    return R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform highp samplerExternalOES movie;
)"+movieBody(retain);
}
