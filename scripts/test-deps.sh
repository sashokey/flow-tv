set -euo pipefail
export PYTHONWARNINGS=error
. "$(dirname "$0")/native-env.sh" "$1"
bash "${root}/scripts/python-check.sh" "${out}"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
python3 -B -Werror "${root}/scripts/verify-engine.py" shaders "${out}"
python3 -B -Werror "${root}/scripts/verify-engine.py" release "${out}"
bash "${root}/scripts/check-rust.sh" "${out}" android
bash "${root}/scripts/check-rust.sh" "${out}" host
FLOW_GLES="${out}/port/engine/crates/svpflow2/src/gles.rs" rustc --edition=2024 -Dwarnings --test "${root}/tests/gles.rs" -o "${temp}/gles"
"${temp}/gles" --test-threads=1
python3 -B -Werror -m unittest discover -s "${root}/tests" -p test_patches.py
python3 -B -Werror "${root}/tests/check_patch_workflow.py" "${FLOW_CACHE:-${out}/archives}/osvp.tar.gz"
python3 -B -Werror "${root}/tests/deps/test_inputs.py"
python3 -B -Werror "${root}/tests/deps/test_diagnostics.py"
python3 -B -Werror "${root}/tests/deps/test_edits.py" "${out}"
python3 -B -Werror "${root}/tests/deps/check.py" "${out}"
python3 -B -Werror "${root}/scripts/decoder.py" "${out}" verify
python3 -B -Werror "${root}/tests/deps/test_decoder.py" "${out}"
python3 -B -Werror "${root}/tests/deps/test_host_tools.py" "${out}"
python3 -B -Werror "${root}/tests/deps/test_materials.py" "${out}"
for feature in HTTP_PROTOCOL HTTPS_PROTOCOL TLS_PROTOCOL TCP_PROTOCOL HEVC_MEDIACODEC_DECODER H264_MEDIACODEC_DECODER; do
    grep -qh "^#define CONFIG_${feature} 1" "${out}/native/ffmpeg"/config*.h
done
for feature in OPENSSL JNI MEDIACODEC; do
    grep -q "^#define CONFIG_${feature} 1" "${out}/native/ffmpeg/config.h"
done
test -s "${out}/notices/osvp/LICENSE"
test -s "${out}/notices/ffmpeg/COPYING.LGPLv2.1"
for lib in "${out}/dist"/*.so; do
    llvm-readelf -h "${lib}" | grep 'Machine:.*ARM' >/dev/null
done
