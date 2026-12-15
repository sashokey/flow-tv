if crate::gles::active() && selected == 23
            && !neither && params.fast_gpu() && sad_masks.is_none() && !params.linear
            && params.cubic == 0 && matches!(shape.pel, 1 | 2) && blend.is_none()
        {
@CONFIG@
            if let Some(output) = unsafe { api.copy(source,core) } {
                crate::gles::queue(output as usize,config,[width,height],[bwd_x,fwd_y,fwd_x,bwd_y,prev_x,next_y,next_x,prev_y],&cover_fwd,&cover_bwd,neighbors_ok);
@TIMING@
            }
        }
