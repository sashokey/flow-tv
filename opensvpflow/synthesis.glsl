#version 310 es
precision highp float;
precision highp int;
layout(binding=0) uniform highp sampler2D previous;
layout(binding=1) uniform highp sampler2D following;
layout(binding=2) uniform highp sampler2D adjacent;
layout(binding=3) uniform highp sampler2D coverage;
#ifdef ASSESS
layout(binding=4) uniform highp sampler2D truth;
#endif
layout(binding=6) uniform highp sampler2D field;
layout(std430,binding=0) buffer Proof {uint changes; uint distinct; uint outside; uint moving; uint edges; uint covered; uint sampled; uint reserved; uint errors[32];};
uniform vec2 size;
uniform vec2 blockSize;
uniform vec2 origin;
uniform float time;
uniform float sadBlend;
uniform int algorithm;
in vec2 uv;
out vec4 color;

vec3 median3(vec3 a,vec3 b,vec3 c){
    return max(min(a,b),min(max(a,b),c));
}
#ifdef ASSESS
void assess(int id,float predicted,float actual,bool edge){
    uint error=uint(round(abs(predicted-actual)*255.));
    atomicAdd(errors[4*id],error);
    atomicAdd(errors[4*id+1],error*error);
    if(error>24u)atomicAdd(errors[4*id+2],1u);
    if(edge)atomicAdd(errors[4*id+3],error);
}
#endif
void main(){
    vec2 p=vec2(uv.x,1.-uv.y);
    vec2 at=floor(p*size);
    vec2 coord=(floor(at*.5)*2.+.5-origin)/blockSize;
    bool probe=(int(gl_FragCoord.x)&15)==7 && (int(gl_FragCoord.y)&7)==3;
    vec3 result;
#ifdef ASSESS
    result=texture(truth,p).rgb;
    if(probe&&algorithm==23){
#endif
    vec4 motion=texture(field,coord);
    vec3 ref_f=texture(previous,p+motion.xw*time/size).rgb;
    vec3 ref_b=texture(following,p+motion.zy*(1.-time)/size).rgb;
    vec3 ref_f0=texture(previous,p).rgb;
    vec3 ref_b0=texture(following,p).rgb;
    vec2 occ=texture(coverage,coord).rg;
    vec4 mask=vec4(0.,occ,0.);
    @PAIR@
    if(algorithm==23 && max(mask.y,mask.z)>@LIMIT@){
        vec4 extra=texture(adjacent,coord);
        if(@MASK_Y@){
            vec3 ref_bb=texture(following,p+extra.zy*(1.-time)/size).rgb;
@LOW@
        }
        if(@MASK_Z@){
            vec3 ref_ff=texture(previous,p+extra.xw*time/size).rgb;
@HIGH@
        }
    }
    vec3 a1=@ALGO1@;
    vec3 a2=@ALGO2@;
    vec3 a11=@ALGO11@;
    vec3 a13=@ALGO13@;
    vec3 a21=@ALGO21@;
    vec3 a22=@ALGO22@;
    vec3 a23=@ALGO23@;
    float a=ref_f0.r,b=ref_b0.r;
#ifdef ASSESS
        float z=result.r;
        atomicAdd(sampled,1u);
        if(abs(a-b)>6./255.){
            float dx=texture(truth,p+vec2(1./size.x,0.)).r-texture(truth,p-vec2(1./size.x,0.)).r;
            float dy=texture(truth,p+vec2(0.,1./size.y)).r-texture(truth,p-vec2(0.,1./size.y)).r;
            bool edge=max(abs(dx),abs(dy))>16./255.;
            atomicAdd(moving,1u);
            if(edge)atomicAdd(edges,1u);
            if(max(mask.y,mask.z)>@LIMIT@)atomicAdd(covered,1u);
            assess(0,a1.r,z,edge);
            assess(1,a2.r,z,edge);
            assess(2,a11.r,z,edge);
            assess(3,a13.r,z,edge);
            assess(4,a21.r,z,edge);
            assess(5,a22.r,z,edge);
            assess(6,algorithm==23?a23.r:(algorithm==21?a21.r:a13.r),z,edge);
            assess(7,mix(a,b,time),z,edge);
        }
    }
#else
    if(algorithm==1)result=a1;
    else if(algorithm==2)result=a2;
    else if(algorithm==11)result=a11;
    else if(algorithm==13)result=a13;
    else if(algorithm==21)result=a21;
    else if(algorithm==22)result=a22;
    else result=a23;
    if(probe){
        float z=result.r;
        if(abs(a-b)>6./255.)atomicAdd(changes,1u);
        if(min(abs(z-a),abs(z-b))>2./255.&&abs(z-mix(a,b,time))>3./255.)atomicAdd(distinct,1u);
        if(z+4./255.<min(a,b)||z>max(a,b)+4./255.)atomicAdd(outside,1u);
        if(algorithm==23&&max(mask.y,mask.z)>@LIMIT@)atomicAdd(covered,1u);
    }
#endif
    float y=(result.r-16./255.)*1.164384;
    float u=result.g-128./255.;
    float v=result.b-128./255.;
    color=vec4(y+1.792741*v,y-.213249*u-.532909*v,y+2.112402*u,1.);
}
