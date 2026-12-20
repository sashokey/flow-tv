1i\
#[cfg(target_arch = "arm")]\
fn block_difference(left: &[u8], left_pitch: usize, right: &[u8], right_pitch: usize,\
                    width: usize, height: usize) -> u32 {\
    unsafe extern "C" {\
        fn flow_block_difference(left: *const u8, left_pitch: usize, right: *const u8,\
                                 right_pitch: usize, width: usize, height: usize) -> u32;\
    }\
    assert!(matches!(width, 8 | 16 | 32) && (1..=32).contains(&height));\
    let extent = |pitch: usize| (height - 1).saturating_mul(pitch).saturating_add(width);\
    assert!(left.len() >= extent(left_pitch) && right.len() >= extent(right_pitch));\
    unsafe {\
        flow_block_difference(left.as_ptr(), left_pitch, right.as_ptr(), right_pitch, width, height)\
    }\
}
252i\
    #[cfg(target_arch = "arm")]\
    if matches!(W, 8 | 16 | 32) && (1..=32).contains(&H) {\
        return block_difference(src, W, reference, pitch, W, H);\
    }
271i\
    #[cfg(target_arch = "arm")]\
    if matches!(W, 8 | 16 | 32) && H.is_multiple_of(2) && (2..=64).contains(&H) {\
        return block_difference(src, W * 2, reference, pitch.saturating_mul(2), W, H / 2) * 2;\
    }
308i\
    #[cfg(target_arch = "arm")]\
    if matches!(shape.width, 8 | 16 | 32) && (1..=32).contains(&shape.height) {\
        return block_difference(a, a_pitch, b, b_pitch, shape.width, shape.height);\
    }
