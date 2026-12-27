#include "handoff.h"
extern "C" {
#include <libavcodec/mediacodec.h>
int releaseFrame(AVMediaCodecBuffer*,int) asm("__real_av_mediacodec_release_buffer");
int queueFrame(AVMediaCodecBuffer*,int) asm("__wrap_av_mediacodec_release_buffer");
}

static Handoff surface;

extern "C" void flow_frame_consumed(bool active){
    surface.consumed(active);
}

extern "C" int queueFrame(AVMediaCodecBuffer* buffer,int render){
    if(render)surface.reserve(std::chrono::milliseconds(80));
    const int status=releaseFrame(buffer,render);
    if(render&&status<0)surface.consumed(false);
    return status;
}
