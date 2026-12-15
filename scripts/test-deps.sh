set -eu
. "$(dirname "$0")/native-env.sh" "$1"
python3 -B -m unittest discover -s "$root/tests" -p test_patches.py
python3 -B "$root/tests/check_patch_workflow.py" "${FLOW_CACHE:-$out/archives}/osvp.tar.gz"
python3 -B "$root/tests/deps/test_inputs.py"
python3 -B "$root/tests/deps/check.py" "$out"
python3 -B "$root/tests/deps/test_host_tools.py" "$out"
python3 -B "$root/tests/deps/test_materials.py" "$out"
for feature in HTTP_PROTOCOL HTTPS_PROTOCOL TLS_PROTOCOL TCP_PROTOCOL HEVC_MEDIACODEC_DECODER H264_MEDIACODEC_DECODER; do
    grep -qh "^#define CONFIG_${feature} 1" "$out/native/ffmpeg"/config*.h
done
for feature in OPENSSL JNI MEDIACODEC; do
    grep -q "^#define CONFIG_${feature} 1" "$out/native/ffmpeg/config.h"
done
test -s "$out/notices/osvp/LICENSE"
test -s "$out/notices/ffmpeg/COPYING.LGPLv2.1"
for lib in "$out/dist"/*.so; do
    llvm-readelf -h "$lib" | grep -q 'Machine:.*ARM'
done
