1i\
use std::sync::{Mutex, atomic::{AtomicBool, Ordering}};\
use svpflow_core::smooth_engine::GpuParams;
$a\
struct Job {\
    handle: usize,\
    params: GpuParams,\
    grid: [i32; 2],\
    vectors: Vec<i16>,\
    cover: Vec<u8>,\
    neighbors: bool,\
}\
static ACTIVE: AtomicBool = AtomicBool::new(false);\
static QUEUED: Mutex<Option<Job>> = Mutex::new(None);\
static CUT: Mutex<Option<(usize,bool)>> = Mutex::new(None);\
\
#[unsafe(no_mangle)]\
pub extern "C" fn osvp_gles_enable(value: i32) {\
    ACTIVE.store(value != 0, Ordering::Release);\
    QUEUED.lock().unwrap().take();\
    CUT.lock().unwrap().take();\
}\
\
pub fn cut(handle: usize, next: bool) {\
    *CUT.lock().unwrap() = Some((handle,next));\
}\
\
pub fn active() -> bool {\
    ACTIVE.load(Ordering::Acquire)\
}\
\
pub fn queue(handle: usize, params: GpuParams, grid: [i32; 2], channels: [&[u16];8], cover_f: &[u8], cover_b: &[u8], neighbors: bool) {\
    let count = (grid[0]*grid[1]) as usize;\
    let mut vectors = Vec::with_capacity(8*count);\
    let mut cover = Vec::with_capacity(2*count);\
    for i in 0..count {\
        cover.push(cover_f.get(i).copied().unwrap_or(0));\
        cover.push(cover_b.get(i).copied().unwrap_or(0));\
        for c in channels {\
            vectors.push((c[i] as i16) - 1024);\
        }\
    }\
    *QUEUED.lock().unwrap() = Some(Job{handle,params,grid,vectors,cover,neighbors});\
}\
\
type Submit = unsafe extern "C" fn(*mut std::ffi::c_void, *const GpuParams, *const i32, *const i16, *const u8);\
\
#[unsafe(no_mangle)]\
pub unsafe extern "C" fn osvp_gles_take(frame: *const std::ffi::c_void, context: *mut std::ffi::c_void, submit: Submit) -> i32 {\
    if let Some((handle,next)) = CUT.lock().unwrap().take() {\
        return if handle == frame as usize {3 + i32::from(next)} else {-1};\
    }\
    let Some(job) = QUEUED.lock().unwrap().take() else { return -1; };\
    if job.handle != frame as usize {return -1;}\
    unsafe { submit(context,&job.params,job.grid.as_ptr(),job.vectors.as_ptr(),job.cover.as_ptr()) };\
    if job.neighbors {1} else {2}\
}
