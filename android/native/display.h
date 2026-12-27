#pragma once
#include "timing.h"
#include "sequence.h"
#include "surface.h"
#include <cstring>
#include <mutex>
#include <android/hardware_buffer.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl31.h>
#include "warp.h"
#include "flow_shader.h"
#include <GLES2/gl2ext.h>
#include <android/native_window_jni.h>
#include <android/surface_texture_jni.h>
#include <ctime>
#include <deque>
#include <vector>
#include <stdexcept>
#include <string>
#include <memory>
inline Ns now(){
    timespec t;
    clock_gettime(CLOCK_MONOTONIC,&t);
    return t.tv_sec*1000000000LL+t.tv_nsec;
}
inline void check(bool ok,const char* why){if(!ok)throw std::runtime_error(why);}
struct OutputWindow {
    EGLDisplay display;
    ANativeWindow* window;
    EGLSurface surface=EGL_NO_SURFACE;
    OutputWindow(EGLDisplay d,EGLConfig config,JNIEnv* env,jobject output):display(d),
        window(ANativeWindow_fromSurface(env,output)){
        check(window,"window");
        surface=eglCreateWindowSurface(d,config,window,nullptr);
        if(!surface){
            ANativeWindow_release(window);
            throw std::runtime_error("surface");
        }
    }
    ~OutputWindow(){
        eglDestroySurface(display,surface);
        ANativeWindow_release(window);
    }
};
inline SurfaceGate<OutputWindow> outputGate;

class Display {
    EGLDisplay d=EGL_NO_DISPLAY;
    EGLSurface offscreen=EGL_NO_SURFACE;
    int owner=0;
    FirstFrame first;
    SwapTiming swaps;
    Ns outputPeriod=0;
    static int64_t elapsedMillis(){
        timespec elapsed{};
        if(clock_gettime(CLOCK_BOOTTIME,&elapsed)!=0)return INT64_MAX;
        return int64_t(elapsed.tv_sec)*1000+elapsed.tv_nsec/1000000;
    }
    PFNEGLPRESENTATIONTIMEANDROIDPROC presentAt=nullptr;
    EGLContext ctx=EGL_NO_CONTEXT;

    ASurfaceTexture* source=nullptr;
    jobject javaTexture=nullptr;
    JNIEnv* env;
    GLuint oes=0,basic=0,fbo=0,packed=0,warpProgram=0;
    GLuint adjacent=0,maskTexture=0;
    GLuint storeColor=0,showColor=0,reduce=0;
    struct Slot { GLuint id=0; std::weak_ptr<Pixels> owner; };
    Slot resident[18];
    Slot* previousSlot=nullptr;
    Size canvas{};
    GLfloat transform[16]={};
    Size buffers{};
    struct Shared {
        AHardwareBuffer* buffer=nullptr;
        EGLImageKHR image=nullptr;
        GLuint tex=0;
        GLsync fence=nullptr;
        size_t stride=0,rows=0;
        void create(EGLDisplay display,int w,int h){
            AHardwareBuffer_Desc desc{};
            check(w>0&&h>0,"buffer size");
            desc.width=uint32_t(w);desc.height=uint32_t(h);desc.layers=1;
            desc.format=AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
            desc.usage=AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN|AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
            check(!AHardwareBuffer_allocate(&desc,&buffer),"display");
            AHardwareBuffer_describe(buffer,&desc);
            check(desc.stride>=uint32_t(w)&&desc.height>=uint32_t(h)&&desc.stride<=SIZE_MAX/4,"buffer stride");
            stride=size_t(desc.stride)*4;
            rows=desc.height;
            check(rows<=SIZE_MAX/stride,"buffer capacity");
            auto client=reinterpret_cast<PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC>(eglGetProcAddress("eglGetNativeClientBufferANDROID"));
            auto createImage=reinterpret_cast<PFNEGLCREATEIMAGEKHRPROC>(eglGetProcAddress("eglCreateImageKHR"));
            auto attach=reinterpret_cast<PFNGLEGLIMAGETARGETTEXTURE2DOESPROC>(eglGetProcAddress("glEGLImageTargetTexture2DOES"));
            check(client&&createImage&&attach,"display");
            image=createImage(display,EGL_NO_CONTEXT,EGL_NATIVE_BUFFER_ANDROID,client(buffer),nullptr);
            check(image,"display");
            glGenTextures(1,&tex);
            glBindTexture(GL_TEXTURE_2D,tex);
            attach(GL_TEXTURE_2D,image);
        }
        void close(EGLDisplay display){
            if(fence)glDeleteSync(fence);
            if(image){
                auto destroy=reinterpret_cast<PFNEGLDESTROYIMAGEKHRPROC>(eglGetProcAddress("eglDestroyImageKHR"));
                if(destroy)destroy(display,image);
            }
            if(buffer)AHardwareBuffer_release(buffer);
        }
        Image copy(Size size){
            GLenum done=glClientWaitSync(fence,GL_SYNC_FLUSH_COMMANDS_BIT,250000000);
            glDeleteSync(fence);fence=nullptr;
            if(done==GL_TIMEOUT_EXPIRED)return std::make_shared<Pixels>(Size{});
            check(done==GL_ALREADY_SIGNALED||done==GL_CONDITION_SATISFIED,"display");
            auto im=std::make_shared<Pixels>(size);
            const size_t width=size_t(size.w),height=size_t(size.h)*3/2;
            check(width<=stride&&height<=rows,"buffer dimensions");
            void* data=nullptr;
            check(!AHardwareBuffer_lock(buffer,AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN,-1,nullptr,&data),"display");
            auto bytes=foreignBuffer(static_cast<const uint8_t*>(data),height*stride);
            if(!bytes.empty()){
                auto pixels=std::span(im->data);
                for(size_t y=0;y<height;++y){
                    auto row=bytes.subspan(y*stride,width);
                    std::copy(row.begin(),row.end(),pixels.subspan(y*width,width).begin());
                }
            }
            AHardwareBuffer_unlock(buffer,nullptr);
            check(!bytes.empty(),"buffer data");
            return im;
        }
    };
    std::array<Shared,2> transfer{};
    size_t turn=0;
    GLuint shader(GLenum type,const char* code){
        GLuint id=glCreateShader(type);
        glShaderSource(id,1,&code,nullptr);
        glCompileShader(id);
        GLint ok;
        glGetShaderiv(id,GL_COMPILE_STATUS,&ok);
        check(ok,"display");
        return id;
    }
    GLuint program(const char* body){
        std::string vertex=R"(#version 300 es
out vec2 uv;
void main(){
    vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);
    uv=p;
    gl_Position=vec4(p*2.-1.,0.,1.);
})";
        if(std::string_view(body).starts_with("#version 310"))vertex.replace(9,3,"310");
        GLuint vert=shader(GL_VERTEX_SHADER,vertex.c_str());
        GLuint frag=shader(GL_FRAGMENT_SHADER,body);
        GLuint id=glCreateProgram();
        glAttachShader(id,vert);glAttachShader(id,frag);glLinkProgram(id);
        GLint ok;glGetProgramiv(id,GL_LINK_STATUS,&ok);
        check(ok,"display");
        glDeleteShader(vert);glDeleteShader(frag);
        return id;
    }
    void textureParams(GLenum type){
        glTexParameteri(type,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(type,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(type,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(type,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
    }
    void compile(){
        basic=program(R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES movie;
uniform mat4 tr;
in vec2 uv;
out vec4 color;
void main(){color=texture(movie,(tr*vec4(uv,0.,1.)).xy);})");
    }
    void external(GLuint id){
        glUseProgram(id);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,oes);
        glUniformMatrix4fv(glGetUniformLocation(id,"tr"),1,GL_FALSE,transform);
    }
    template<class Draw> void present(Ns deadline,Draw draw){
        bool shown=outputGate.draw(owner,[&](OutputWindow& output){
            auto s=output.surface;
            check(eglMakeCurrent(d,s,s,ctx),"attach");
            try{
                draw();
                if(deadline>0)glFinish();
                if(deadline>0&&presentAt){
                    const Ns scheduledTime=swaps.schedule(deadline,now(),outputPeriod);
                    check(presentAt(d,s,scheduledTime),"presentation_time");
                }
                first.submit(elapsedMillis,[&]{check(eglSwapBuffers(d,s),"swap");});
                if(deadline>0&&presentAt)swaps.complete(now());
            }catch(...){
                eglMakeCurrent(d,offscreen,offscreen,ctx);
                throw;
            }
            check(eglMakeCurrent(d,offscreen,offscreen,ctx),"detach");
        });
        check(shown,"detached");
    }

    void viewport(Size video){
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);
        double k=std::min({1.,double(screen.w)/video.w,double(screen.h)/video.h});
        int w=std::lround(video.w*k),h=std::lround(video.h*k);
        glViewport((screen.w-w)/2,(screen.h-h)/2,w,h);
    }
public:
    Ns postponement()const{return swaps.postponement();}
    void refresh(Ns interval){outputPeriod=interval;}
    Ns presentation(Ns fallback)const{return scheduled()?swaps.deadline():fallback;}
    bool scheduled()const{return presentAt!=nullptr;}
    bool hasPresented()const{return first.shown();}
    bool canStart()const{return first.allowed(elapsedMillis);}
    void checkStartup()const{first.check(elapsedMillis);}
    Size screen{};
    jobject surface=nullptr;
    Display(JNIEnv* e,int64_t firstFrameDeadline):first(firstFrameDeadline),env(e){}
    void init(jobject output,jclass activity,int key){
        owner=key;
        d=eglGetDisplay(EGL_DEFAULT_DISPLAY);
        check(eglInitialize(d,nullptr,nullptr),"display");
        const char* extensions=eglQueryString(d,EGL_EXTENSIONS);
        if(extensions&&(" "+std::string(extensions)+" ").find(" EGL_ANDROID_presentation_time ")!=std::string::npos)
            presentAt=reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(eglGetProcAddress("eglPresentationTimeANDROID"));
        EGLint attrs[]={EGL_SURFACE_TYPE,EGL_WINDOW_BIT|EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT_KHR,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_NONE};
        EGLConfig config;EGLint count;
        check(eglChooseConfig(d,attrs,&config,1,&count)&&count,"display");
        EGLint params[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE};
        ctx=eglCreateContext(d,config,EGL_NO_CONTEXT,params);
        EGLint pixels[]={EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE};
        offscreen=eglCreatePbufferSurface(d,config,pixels);
        check(offscreen&&ctx&&eglMakeCurrent(d,offscreen,offscreen,ctx),"display");
        check(outputGate.attach(key,d,config,env,output),"canceled");
        check(outputGate.draw(key,[&](OutputWindow& active){
            eglQuerySurface(d,active.surface,EGL_WIDTH,&screen.w);
            eglQuerySurface(d,active.surface,EGL_HEIGHT,&screen.h);
        })&&screen.w>0&&screen.h>0,"screen");
        compile();
        glDisable(GL_DITHER);
        glGenTextures(1,&oes);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,oes);textureParams(GL_TEXTURE_EXTERNAL_OES);
        auto method=env->GetStaticMethodID(activity,"texture","(II)Landroid/graphics/SurfaceTexture;");
        javaTexture=env->CallStaticObjectMethod(activity,method,int(oes),key);
        source=ASurfaceTexture_fromSurfaceTexture(env,javaTexture);
        jclass cls=env->FindClass("android/view/Surface");
        auto constructor=env->GetMethodID(cls,"<init>","(Landroid/graphics/SurfaceTexture;)V");
        surface=env->NewGlobalRef(env->NewObject(cls,constructor,javaTexture));

        glGenTextures(1,&packed);glGenFramebuffers(1,&fbo);
        glPixelStorei(GL_UNPACK_ALIGNMENT,1);
    }

    Ns acquire(){
        check(ASurfaceTexture_updateTexImage(source)==0,"texture");
        ASurfaceTexture_getTransformMatrix(source,transform);
        return ASurfaceTexture_getTimestamp(source);
    }

    void discardPending(){
        check(ASurfaceTexture_updateTexImage(source)==0,"discard");
    }

    template<class Commands> void rebind(jclass activity,Commands& commands){
        static int token=0;
        int id=--token;
        {
            std::lock_guard lock(commands.guard);
            check(commands.ticket==owner,"canceled");
            commands.frames=0;
            commands.callback=id;
        }
        auto method=env->GetStaticMethodID(activity,"listen","(Landroid/graphics/SurfaceTexture;I)V");
        env->CallStaticVoidMethod(activity,method,javaTexture,id);
        check(!env->ExceptionCheck(),"listener");
    }
    void reset(){
        swaps.reset();
        previousSlot=nullptr;
        turn=0;
        for(auto& shared:transfer){
            if(shared.fence)glDeleteSync(shared.fence);
            shared.fence=nullptr;
        }
    }

    void direct(Size size){
        present(0,[&]{
            viewport(size);
            external(basic);
            glDrawArrays(GL_TRIANGLES,0,3);
        });
    }
    bool available()const{
        for(auto& item:resident)if(&item!=previousSlot&&item.owner.expired())return true;
        return false;
    }
    Image retain(Size size){
        canvas=size;
        Slot* slot=nullptr;
        for(auto& item:resident)if(&item!=previousSlot&&item.owner.expired()){slot=&item;break;}
        check(slot,"display");
        glActiveTexture(GL_TEXTURE0);
        if(!slot->id){
            glGenTextures(1,&slot->id);
            glBindTexture(GL_TEXTURE_2D,slot->id);textureParams(GL_TEXTURE_2D);
            glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,size.w,size.h);
        }
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,slot->id,0);
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"display");
        glViewport(0,0,size.w,size.h);
        external(storeColor);
        glDrawArrays(GL_TRIANGLES,0,3);
        const Size analysis=motionSize(size);
        int w=analysis.w/4,h=analysis.h*3/2;
        if(!buffers.w){
            for(auto& shared:transfer)shared.create(d,w,h);
            buffers=analysis;
        }
        auto& next=transfer[turn%2];
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,next.tex,0);
        glViewport(0,0,w,h);
        glUseProgram(reduce);
        glBindTexture(GL_TEXTURE_2D,slot->id);
        glUniform2f(glGetUniformLocation(reduce,"size"),float(analysis.w),float(analysis.h));
        glDrawArrays(GL_TRIANGLES,0,3);
        next.fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
        check(next.fence,"fence");
        glFlush();
        ++turn;
        Image image;
        if(previousSlot){
            image=transfer[turn%2].copy(analysis);
            image->texture=previousSlot->id;
            previousSlot->owner=image;
        }
        previousSlot=slot;
        check(glGetError()==GL_NO_ERROR,"display");
        return image;
    }
    Image previewFrame() const {
        check(previousSlot,"preview");
        auto image=std::make_shared<Pixels>(Size{});
        image->texture=previousSlot->id;
        return image;
    }
    Image finishRead(){
        if(!previousSlot)return {};
        auto image=transfer[(turn-1)%2].copy(buffers);
        image->texture=previousSlot->id;
        previousSlot->owner=image;
        previousSlot=nullptr;
        return image;
    }
    void setupWarp(){
        storeColor=program(R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES movie;
uniform mat4 tr;
in vec2 uv;
out vec4 color;
void main(){
    vec3 rgb=texture(movie,(tr*vec4(uv.x,1.-uv.y,0.,1.)).xy).rgb;
    color=vec4(dot(rgb,vec3(.182586,.614231,.062007))+16./255.,
               dot(rgb,vec3(-.100644,-.338572,.439216))+128./255.,
               dot(rgb,vec3(.439216,-.398942,-.040274))+128./255.,1.);
})");
        reduce=program(R"(#version 300 es
precision highp float;
uniform sampler2D photo;
uniform vec2 size;
out vec4 color;
void main(){
    vec2 p=gl_FragCoord.xy;
    float x=(p.x-.5)*4.,y=p.y,stepX=1./size.x;
    vec3 channel=vec3(1.,0.,0.);
    if(y>size.y){
        y-=size.y;
        channel=vec3(0.,1.,0.);
        if(y>size.y*.25){y-=size.y*.25;channel=vec3(0.,0.,1.);}
        y=(y-.5)*4.+1.;
        if(x>=size.x*.5){x-=size.x*.5;y+=2.;}
        stepX*=2.;
    }
    vec2 a=vec2((x+.5)*stepX,y/size.y),dx=vec2(stepX,0.);
    color=vec4(dot(texture(photo,a).rgb,channel),dot(texture(photo,a+dx).rgb,channel),
               dot(texture(photo,a+2.*dx).rgb,channel),dot(texture(photo,a+3.*dx).rgb,channel));
})");
        showColor=program(R"(#version 300 es
precision highp float;
uniform sampler2D photo;
in vec2 uv;
out vec4 color;
void main(){
    vec3 yuv=texture(photo,vec2(uv.x,1.-uv.y)).rgb-vec3(16.,128.,128.)/255.;
    float y=yuv.r*1.164384;
    color=vec4(y+1.792741*yuv.b,y-.213249*yuv.g-.532909*yuv.b,y+2.112402*yuv.g,1.);
})");
        glGenTextures(1,&adjacent);
        glGenTextures(1,&maskTexture);
        std::string shaderText=synthesis;
        warpProgram=program(shaderText.c_str());
    }

    void render(const std::array<Image,2>& images,const Warp& w,Ns deadline){
        glUseProgram(warpProgram);
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,images[0]->texture);
        glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,images[1]->texture);
        glActiveTexture(GL_TEXTURE2);glBindTexture(GL_TEXTURE_2D,adjacent);
        textureParams(GL_TEXTURE_2D);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,w.grid.w,w.grid.h,0,GL_RGBA,GL_FLOAT,w.extended.data());
        glActiveTexture(GL_TEXTURE3);glBindTexture(GL_TEXTURE_2D,maskTexture);
        textureParams(GL_TEXTURE_2D);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RG8,w.grid.w,w.grid.h,0,GL_RG,GL_UNSIGNED_BYTE,w.coverage.data());
        glActiveTexture(GL_TEXTURE6);glBindTexture(GL_TEXTURE_2D,packed);
        textureParams(GL_TEXTURE_2D);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,w.grid.w,w.grid.h,0,GL_RGBA,GL_FLOAT,w.xy.data());
        auto location=[&](const char* name){return glGetUniformLocation(warpProgram,name);};
        glUniform2f(location("size"),2.f*float(buffers.w),2.f*float(buffers.h));
        glUniform2f(location("blockSize"),float(w.block.w),float(w.block.h));
        glUniform2f(location("origin"),float(w.origin.w),float(w.origin.h));
        glUniform1f(location("time"),float(w.phase)/256);
        present(deadline,[&]{
            viewport(canvas);
            glDrawArrays(GL_TRIANGLES,0,3);
            check(glGetError()==GL_NO_ERROR,"display");
        });
    }
    void video(const Image& image,Ns deadline=0){
        present(deadline,[&]{
            viewport(canvas);glUseProgram(showColor);
            glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,image->texture);
            glDrawArrays(GL_TRIANGLES,0,3);
        });
    }
    ~Display(){
        outputGate.detach(owner);
        if(surface){
            auto release=env->GetMethodID(env->GetObjectClass(surface),"release","()V");
            env->CallVoidMethod(surface,release);env->DeleteGlobalRef(surface);
        }
        if(source)ASurfaceTexture_release(source);
        if(javaTexture)env->CallVoidMethod(javaTexture,env->GetMethodID(env->GetObjectClass(javaTexture),"release","()V"));
        if(d){
            for(auto& shared:transfer)shared.close(d);
            eglMakeCurrent(d,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
            if(offscreen)eglDestroySurface(d,offscreen);
            if(ctx)eglDestroyContext(d,ctx);
            eglTerminate(d);
        }
    }
};
