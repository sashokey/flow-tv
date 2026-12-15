extern crate self as svpflow_core;

pub mod smooth_engine {
    pub struct GpuParams;
}

mod gles {
    include!(env!("FLOW_GLES"));

    #[test]
    fn rejects_incomplete_vectors() {
        queue(1, GpuParams, [1, 1], [&[]; 8], &[], &[], false);
        assert!(QUEUED.lock().is_ok_and(|job| job.is_none()));
    }

    #[test]
    fn preserves_signed_motion_and_padding() {
        queue(2, GpuParams, [1, 1], [&[65535]; 8], &[3], &[], true);
        let Ok(slot) = QUEUED.lock() else { panic!() };
        let Some(job) = slot.as_ref() else { panic!() };
        assert_eq!(job.vectors, [-1025; 8]);
        assert_eq!(job.cover, [3, 0]);
        assert!(job.neighbors);
    }

    #[test]
    fn survives_a_poisoned_slot() {
        assert!(std::panic::catch_unwind(|| {
            let _guard = CUT.lock();
            panic!();
        }).is_err());
        cut(7, true);
        assert!(!active());
    }
}
