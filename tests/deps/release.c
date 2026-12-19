#include <errno.h>
#include <inttypes.h>
#include <stdatomic.h>
#include <stddef.h>

typedef struct {
    void *avctx;
    int delay_flush;
    atomic_int serial;
    atomic_int hw_buffer_count;
    int *codec;
} MediaCodecDecContext;

typedef struct {
    MediaCodecDecContext *ctx;
    atomic_int released;
    int serial;
    int index;
    int64_t pts;
} AVMediaCodecBuffer;

enum { AV_LOG_DEBUG = 48 };
#define AVERROR(value) (-(value))

static int stale_context;

static void av_log(const void *owner, int level, const char *message, ...) {
    if (level == AV_LOG_DEBUG && message && owner) stale_context = 1;
}

static int ff_AMediaCodec_releaseOutputBuffer(int *calls, int index, int render) {
    if (index != 9 || !render) return -1;
    ++*calls;
    return 0;
}

#include "release.inc"

static void initialize(MediaCodecDecContext *s, void *avctx) {
    (void)avctx;
#include "context.inc"
}

int main(void) {
    int decoder = 1;
    int calls = 0;
    MediaCodecDecContext state = {.delay_flush = 1, .hw_buffer_count = 1, .codec = &calls};
    initialize(&state, &decoder);
    AVMediaCodecBuffer frame = {.ctx = &state, .index = 9};
    decoder = 0;
    if (av_mediacodec_release_buffer(&frame, 1) != 0) return 2;
    if (av_mediacodec_release_buffer(&frame, 1) != -ENOENT) return 3;
    if (calls != 1 || atomic_load(&state.hw_buffer_count) != 0) return 4;
    return stale_context;
}
