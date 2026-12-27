set -euo pipefail
. "$(dirname "$0")/native-env.sh" "$1"
python3 -B -Werror "${root}/scripts/quality.py" "${out}" toolchain
python3 -B -Werror "${root}/scripts/quality.py" "${out}" crates
export DYLD_FALLBACK_LIBRARY_PATH="${out}/tools/lib"
export FLOW_GLES="${out}/port/engine/crates/svpflow2/src/gles.rs"
cd "${root}"
python3 -B -Werror scripts/rust_checks.py "${out}" verify
checks=(
    --force-warn clippy::all --force-warn clippy::pedantic
    --force-warn clippy::unwrap_used --force-warn clippy::expect_used
    --force-warn clippy::indexing_slicing --force-warn clippy::cast_ptr_alignment
    --force-warn clippy::as_ptr_cast_mut --force-warn clippy::transmute_ptr_to_ptr
    --force-warn clippy::multiple_unsafe_ops_per_block --force-warn clippy::allow_attributes
    --force-warn clippy::unchecked_time_subtraction
    --force-warn clippy::dbg_macro --force-warn clippy::todo
    --force-warn clippy::unimplemented --force-warn clippy::print_stderr
    --force-warn clippy::print_stdout --force-warn clippy::mem_forget
    --force-warn clippy::lossy_float_literal --force-warn clippy::float_cmp_const
    --force-warn clippy::fn_to_numeric_cast_any --force-warn clippy::mixed_read_write_in_expression
    --force-warn clippy::mutex_atomic --force-warn clippy::rc_mutex
    --force-warn clippy::exit --force-warn clippy::string_slice
    --force-warn clippy::suspicious_xor_used_as_pow --force-warn clippy::transmute_undefined_repr
    --force-warn clippy::transmute_bytes_to_str --force-warn clippy::transmute_ptr_to_ref
    --force-warn clippy::unnecessary_safety_comment --force-warn clippy::unnecessary_safety_doc
    --force-warn clippy::infinite_loop --force-warn clippy::let_underscore_must_use
    --force-warn unused-results --force-warn unused-lifetimes
    --force-warn unused-qualifications --force-warn non-ascii-idents
    --force-warn ffi-unwind-calls --force-warn unsafe-attr-outside-unsafe
    --force-warn unreachable-pub --force-warn unnameable-types
    --force-warn unsafe-op-in-unsafe-fn --force-warn unsafe-code
)
case "$2" in
    host)
        temp=$(mktemp -d)
        trap 'rm -rf "$temp"' EXIT
        clippy-driver --edition=2024 --test --emit=metadata -o "${temp}/test.rmeta" --error-format=json \
            "${checks[@]}" tests/gles.rs 2>&1 | python3 -B -Werror scripts/rust_checks.py "${out}" host
        ;;
    android)
        cd "${out}/port/engine"
        export CARGO_ENCODED_RUSTFLAGS
        CARGO_ENCODED_RUSTFLAGS=$(printf '%s\037%s\037%s' '-Ctarget-cpu=cortex-a8' '-Clink-arg=-Wl,-z,max-page-size=16384' "--remap-path-prefix=${out}=.")
        export CARGO_TARGET_DIR="${out}/rust-gles"
        cargo clippy --release --frozen --target armv7-linux-androideabi -p svpflow1 -p svpflow2 -p svpflow-capi --no-deps --message-format=json -- \
            "${checks[@]}" | python3 -B -Werror "${root}/scripts/rust_checks.py" "${out}"
        ;;
    *) exit 2 ;;
esac
