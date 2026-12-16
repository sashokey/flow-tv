set -euo pipefail
. "$(dirname "$0")/native-env.sh" "$1"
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
        cargo clippy --release --frozen --target armv7-linux-androideabi -p svpflow2 --no-deps --message-format=json -- \
            "${checks[@]}" | python3 -B -Werror "${root}/scripts/rust_checks.py" "${out}"
        ;;
    *) exit 2 ;;
esac
