set -euo pipefail
export PYTHONWARNINGS=error
. "$(dirname "$0")/native-env.sh" "$1"
bash "$root/scripts/transform.sh" "$out/src/osvp" "$out/port"
python3 -B -Werror "$root/scripts/verify-engine.py" shaders "$out"
mkdir -p "$out/stock" "$out/dist"
triple=armv7-linux-androideabi
export DYLD_FALLBACK_LIBRARY_PATH="$out/tools/lib"
export CARGO_ENCODED_RUSTFLAGS
CARGO_ENCODED_RUSTFLAGS=$(printf '%s\037%s\037%s' '-Ctarget-cpu=cortex-a8' '-Clink-arg=-Wl,-z,max-page-size=16384' "--remap-path-prefix=$out=.")
export CARGO_TARGET_DIR="$out/rust-stock"
(
    cd "$out/src/osvp"
    cargo build --release --frozen --target "$triple" -p svpflow-capi -p svpflow1 -p svpflow2
)
cp "$CARGO_TARGET_DIR/$triple"/release/lib{open_svpflow,svpflow1_vs,svpflow2_vs}.so "$out/stock/"
cp "$out/stock"/lib{open_svpflow,svpflow1_vs}.so "$out/dist/"
export CARGO_TARGET_DIR="$out/rust-gles"
(
    cd "$out/port/engine"
    cargo clippy --release --frozen --target "$triple" -p svpflow2 --no-deps --message-format=json -- \
        --force-warn clippy::all --force-warn clippy::unwrap_used --force-warn clippy::expect_used \
        --force-warn unsafe-op-in-unsafe-fn | python3 -B -Werror "$root/scripts/rust_checks.py" "$out"
    cargo build --release --frozen --target "$triple" -p svpflow2
)
cp "$CARGO_TARGET_DIR/$triple/release/libsvpflow2_vs.so" "$out/dist/"
