1i\
@{crates/svpflow-host/src/avs.rs:4:0:23}MutexGuard@{crates/svpflow-host/src/context.rs:1:30:43}, @{crates/svpflow-capi/src/host.rs:7:15:30}Bool, Ordering}};\
@{crates/svpflow2/src/gpu.rs:757:4:46};
$a\
@{crates/svpflow-capi/src/host.rs:398}\
    @{crates/svpflow1/src/analyse/gpu.rs:274}\
    params: GpuParams,\
    grid: [i32; 2],\
@{crates/svpflow1/src/analyse/field.rs:309:8:24}<i16>,\
    cover: Vec<u8>,\
@{crates/svpflow2/src/core.rs:975:4:19}bool,\
}\
static ACTIVE: AtomicBool = @{crates/svpflow2/src/gpu.rs:728:45:67};\
static QUEUED@{crates/svpflow-host/src/avs.rs:584:16:31}Job@{crates/svpflow-host/src/vs4.rs:390:62:84}\
static CUT@{crates/svpflow-host/src/avs.rs:584:16:31}(usize,bool)@{crates/svpflow-host/src/vs4.rs:390:62:84}\
\
fn slot<T>(cell: &@{crates/svpflow-core/src/threads.rs:10:13:26}T>>@{crates/svpflow-capi/src/host.rs:604:9:26}_, Option<T>> {\
    @{crates/svpflow-capi/src/host.rs:701}@{crates/svpflow1/src/analyse_filter.rs:444:48:95}\
}\
\
@{crates/svpflow-capi/src/lib.rs:99}\
pub(crate)@{crates/svpflow-capi/src/lib.rs:100:3:23}gles_enabl@{crates/svpflow-core/src/metadata.rs:280:16:30}{\
    ACTIVE.store(value != 0@{crates/svpflow-host/src/vs4.rs:495:31:52}\
    *slot(&QUEUED) = None;\
    *slot(&CUT) = None;\
}\
\
pub(crate) fn cut(@{crates/svpflow1/src/analyse/gpu.rs:274:4:18} next: bool) {\
    *slot(&CUT) = Some((handle,next));\
}\
\
pub(crate) fn activ@{crates/svpflow2/src/nvof.rs:359:31:44}\
    ACTIVE@{crates/svpflow-host/src/vs4.rs:108:8:32}\
}\
\
pub(crate) fn queue(@{crates/svpflow1/src/analyse/gpu.rs:274:4:18} params: GpuParams, grid: [i32; 2],@{crates/svpflow-core/src/smooth.rs:1822:7:21}u16];8], cover_f: &[u8], cover_b: &[u8],@{crates/svpflow2/src/core.rs:975:7:19}bool) {\
    let@{crates/svpflow2/src/gpu.rs:1727:15:31} = grid;\
@{crates/svpflow1/src/analyse/params.rs:305:4:17}4096@{crates/svpflow1/src/analyse/field.rs:343:32:44}width) || !(1..=4096@{crates/svpflow1/src/analyse/field.rs:343:32:44}height) {\
        *slot(&QUEUED) = None;\
        @{crates/svpflow-capi/src/host.rs:137}\
    }\
@{crates/svpflow2/src/core.rs:3321:8:21}unt)@{crates/svpflow-core/src/smooth_engine.rs:288:13:47} else@{crates/svpflow-wasm/smooth.wgsl:210:24:36};\
    if channel@{crates/svpflow1/src/analyse_filter.rs:128:56:70}channel| channel@{crates/svpflow2/src/gpu.rs:1564:68:85}\
        *slot(&QUEUED) = None;\
        @{crates/svpflow-capi/src/host.rs:137}\
    }\
@{crates/svpflow-core/src/metadata.rs:708:0:41}8*count);\
@{crates/svpflow-core/src/layer.rs:399:0:15}@{crates/svpflow1/src/analyse/field.rs:434:20:44}2*count);\
    @{crates/svpflow-core/src/metadata.rs:337}\
        cover.push(cover_f@{crates/svpflow-core/src/renderer.rs:1020:48:78};\
        cover.push(cover_b@{crates/svpflow-core/src/renderer.rs:1020:48:78};\
@{crates/svpflow-core/src/smooth.rs:1204:4:21}channels {\
@{crates/svpflow-capi/src/host.rs:718:0:21}value) = c.get(i) else {\
                *slot(&QUEUED) = None;\
                @{crates/svpflow-capi/src/host.rs:137}\
            };\
    @{crates/svpflow-core/src/metadata.rs:715:0:21}@{crates/svpflow-capi/src/host.rs:1440}@{crates/svpflow1/src/analyse/field.rs:2512:26:40}1024@{crates/svpflow-capi/src/host.rs:816:40:55});\
        }\
    }\
    *slot(&QUEUED) = Some(Job{handle,params,grid,vectors,cover,neighbors});\
}\
\
type Submi@{crates/svpflow2/src/gpu/vram.rs:15:11:41}@{crates/svpflow-host/src/lib.rs:28:30:47} *const GpuParams,@{crates/svpflow-core/src/smooth.rs:2611:16:28} *const i16,@{crates/svpflow-host/src/vs4.rs:472:69:81}\
\
@{crates/svpflow-capi/src/lib.rs:99}\
pub(crate)@{crates/svpflow-capi/src/lib.rs:822:3:31}les_tak@{crates/svpflow-capi/src/lib.rs:875:39:53}@{crates/svpflow-host/src/lib.rs:28:28:47} context:@{crates/svpflow-host/src/lib.rs:28:24:47} submit: Submit) -> i32 {\
@{crates/svpflow-core/src/smooth_engine.rs:828:8:25}handle,next)) = slot(&CUT).take() {\
@{crates/svpflow-core/src/smooth.rs:4288:12:30}handle == frame as usize {3@{crates/svpflow-core/src/smooth_engine.rs:844:24:42}} else {-1};\
    }\
@{crates/svpflow-capi/src/host.rs:718:8:28}slot(&QUEUED)@{crates/svpflow2/src/gpu/blend.rs:669:39:51}@{crates/svpflow-wasm/webgpu.js:50:43:58};\
    if job.handle != frame as usize {return -1;}\
@{crates/svpflow-capi/src/host.rs:484:8:22}ubmit(context,@{crates/svpflow2/src/gpu/blend.rs:1163:54:69}params,job.grid.as_ptr(),job.vectors.as_ptr(),job.cove@{crates/svpflow2/src/filter.rs:179:50:64}\
    if job.neighbors {1} else {2}\
}
