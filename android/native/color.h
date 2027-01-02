#pragma once
#include <android/data_space.h>
#include <string>

inline bool pqFrame(int space,bool streamPQ){
    const int transfer=space&ADATASPACE_TRANSFER_MASK;
    return transfer==ADATASPACE_TRANSFER_ST2084||
           (transfer==ADATASPACE_TRANSFER_UNSPECIFIED&&streamPQ);
}

inline std::string movieBody(bool retain){
    std::string source=R"(
uniform mat4 tr;
uniform bool pq;
in vec2 uv;
out vec4 color;

vec3 pqNits(vec3 code){
    vec3 power=pow(clamp(code,0.,1.),vec3(32./2523.));
    vec3 ratio=max(power-3424./4096.,0.)/(2413./128.-2392./128.*power);
    return 10000.*pow(ratio,vec3(16384./2610.));
}

vec3 toSDR(vec3 code){
    vec3 wide=pqNits(code);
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
    if(pq)rgb=toSDR(rgb);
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
