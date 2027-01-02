#include "../native/color.h"
#include <array>
#include <cassert>
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iostream>
#define GL_SILENCE_DEPRECATION
#include <OpenGL/OpenGL.h>
#include <OpenGL/gl3.h>

using Pixel=std::array<float,4>;

static GLuint shader(GLenum type,const char* text){
    GLuint id=glCreateShader(type);
    glShaderSource(id,1,&text,nullptr);
    glCompileShader(id);
    GLint ok=0;
    glGetShaderiv(id,GL_COMPILE_STATUS,&ok);
    assert(ok);
    return id;
}

static GLuint program(bool retain){
    GLuint id=glCreateProgram();
    const auto fragment="#version 410 core\nuniform sampler2D movie;\n"+movieBody(retain);
    glAttachShader(id,shader(GL_FRAGMENT_SHADER,fragment.c_str()));
    glAttachShader(id,shader(GL_VERTEX_SHADER,R"(#version 410 core
out vec2 uv;
void main(){
    uv=vec2(0.5);
    gl_Position=vec4((gl_VertexID==1?3.:-1.),(gl_VertexID==2?3.:-1.),0.,1.);
})"));
    glLinkProgram(id);
    GLint linked=0;
    glGetProgramiv(id,GL_LINK_STATUS,&linked);
    assert(linked);
    glUseProgram(id);
    constexpr std::array<float,16> identity{1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1};
    glUniformMatrix4fv(glGetUniformLocation(id,"tr"),1,GL_FALSE,identity.data());
    return id;
}

static void sample(GLuint id,bool pq,Pixel input,Pixel expected){
    glUniform1i(glGetUniformLocation(id,"pq"),pq);
    glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,1,1,0,GL_RGBA,GL_FLOAT,input.data());
    glDrawArrays(GL_TRIANGLES,0,3);
    Pixel output{};
    glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,output.data());
    assert(glGetError()==GL_NO_ERROR);
    for(size_t i=0;i<output.size();++i){
        if(!(std::abs(output.at(i)-expected.at(i))<.003f)){
            std::cerr<<"channel "<<i<<": "<<output.at(i)<<" expected "<<expected.at(i)<<'\n';
            std::exit(1);
        }
    }
}

int main(){
    std::ofstream("direct.frag")<<movieShader(false);
    std::ofstream("retain.frag")<<movieShader(true);
    const std::array attrs{kCGLPFAOpenGLProfile,CGLPixelFormatAttribute(kCGLOGLPVersion_GL4_Core),
                           kCGLPFAAllowOfflineRenderers,CGLPixelFormatAttribute(0)};
    CGLPixelFormatObj format=nullptr;
    GLint count=0;
    assert(CGLChoosePixelFormat(attrs.data(),&format,&count)==kCGLNoError&&count);
    CGLContextObj ctx=nullptr;
    assert(CGLCreateContext(format,nullptr,&ctx)==kCGLNoError);
    CGLReleasePixelFormat(format);
    assert(CGLSetCurrentContext(ctx)==kCGLNoError);
    GLuint vao=0,fbo=0,buffer=0,texture=0;
    glGenVertexArrays(1,&vao);
    glBindVertexArray(vao);
    glGenFramebuffers(1,&fbo);
    glBindFramebuffer(GL_FRAMEBUFFER,fbo);
    glGenRenderbuffers(1,&buffer);
    glBindRenderbuffer(GL_RENDERBUFFER,buffer);
    glRenderbufferStorage(GL_RENDERBUFFER,GL_RGBA32F,1,1);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_RENDERBUFFER,buffer);
    assert(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE);
    glViewport(0,0,1,1);
    glGenTextures(1,&texture);
    glBindTexture(GL_TEXTURE_2D,texture);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
    const GLuint direct=program(false);
    constexpr Pixel white{.508078f,.508078f,.508078f,1};
    constexpr Pixel warm{.508078f,.440282f,.357012f,1};
    sample(direct,true,white,{.74915f,.74915f,.74915f,1});
    sample(direct,true,{0,0,0,1},{0,0,0,1});
    sample(direct,true,{.751827f,.751827f,.751827f,1},{.9611f,.9611f,.9611f,1});
    sample(direct,true,warm,{.794f,.49746f,.32227f,1});
    sample(direct,false,warm,warm);
    const GLuint retained=program(true);
    sample(retained,true,white,{.706f,.502f,.502f,1});
    sample(retained,false,{1,0,0,1},{.24533f,.40132f,.94118f,1});
    CGLSetCurrentContext(nullptr);
    CGLReleaseContext(ctx);
    assert(pqFrame(ADATASPACE_BT2020_PQ,false));
    assert(pqFrame(ADATASPACE_BT2020_ITU_PQ,false));
    assert(pqFrame(ADATASPACE_UNKNOWN,true));
    assert(!pqFrame(ADATASPACE_UNKNOWN,false));
    assert(!pqFrame(ADATASPACE_BT709,true));
    assert(!pqFrame(ADATASPACE_BT2020,false));
    assert(!pqFrame(ADATASPACE_BT2020_HLG,true));
}
