set -euo pipefail
export PYTHONWARNINGS=error
cd "$(dirname "$0")/.."
. scripts/native-warnings.sh
out=$(cd "$1" && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
. scripts/host-env.sh "${out}"
bash scripts/python-check.sh "${out}"
bash scripts/test-launch.sh "${out}"
for test in CadenceTest PlaybackTest SurfaceTest HandoffTest; do
    compile_cpp clang++ "android/tests/${test}.cpp" -o "${temp}/${test}"
    "${temp}/${test}"
    echo "${test} passed"
done
compile_cpp clang++ -idirafter "${out}/tools/android-ndk-r30/toolchains/llvm/prebuilt/darwin-x86_64/sysroot/usr/include" \
    android/tests/ColorTest.cpp -framework OpenGL -o "${temp}/ColorTest"
(cd "${temp}" && ./ColorTest)
for variant in direct retain; do
    "${out}/tools/bin/glslang" -l "${temp}/${variant}.frag"
done
echo "ColorTest passed"
compiler=$(command -v javac)
compiler=$(realpath "${compiler}")
jni="${compiler%/bin/javac}/include"
compile_cpp clang++ -isystem "${jni}" -isystem "${jni}/darwin" -isystem "${out}/prefix/include" \
    -idirafter "${out}/tools/android-ndk-r30/toolchains/llvm/prebuilt/darwin-x86_64/sysroot/usr/include" \
    android/tests/SourceTest.cpp -o "${temp}/SourceTest"
"${temp}/SourceTest"
echo "SourceTest passed"
compile_cpp clang++ -O3 android/tests/BlockDifferenceTest.cpp opensvpflow/block_difference.cpp -o "${temp}/difference"
"${temp}/difference"
echo "BlockDifferenceTest passed"
src=android/src/local/flowtv/player
bash scripts/java-check.sh "${out}" -d "${temp}" \
    "${src}"/{PlaybackControls,OverlayLayout,Lifetime,NetworkAccess,Buffering,Refresh,Viewing}.java \
    android/tests/{ControlsTest,OverlayLayoutTest,LifetimeTest,PermissionTest,BufferingTest,RefreshTest,ViewingTest}.java
for test in ControlsTest OverlayLayoutTest LifetimeTest PermissionTest BufferingTest RefreshTest ViewingTest; do
    java -cp "${temp}" "local.flowtv.player.${test}"
done
bash scripts/java-check.sh "${out}" -d "${temp}/frames" \
    "${src}/FrameSignals.java" android/tests/{HandlerThread,FrameSignalsTest}.java
java -cp "${temp}/frames" local.flowtv.player.FrameSignalsTest
bash scripts/test-deps.sh "${out}"
python3 -B -Werror android/tests/package_test.py "${out}"
. scripts/native-env.sh "${out}"
python3 -B -Werror scripts/quality.py "${out}" toolchain
python3 -B -Werror scripts/quality.py "${out}" crates
python3 -B -Werror scripts/rust_checks.py "${out}" verify
export DYLD_FALLBACK_LIBRARY_PATH="${out}/tools/lib"
python3 -B -Werror scripts/edits.py "${out}" compiled
cargo build --manifest-path "${out}/port/engine/Cargo.toml" --release --frozen \
    --target-dir "${out}/host-motion" -p svpflow-capi -p svpflow1 -p svpflow2
lib="${out}/host-motion/release"
compile_cpp /usr/bin/clang++ -O2 -isystem "${out}/src/osvp/crates/svpflow-capi/include" \
    android/tests/MotionTest.cpp -L"${lib}" -lopen_svpflow -lsvpflow2_vs -o "${temp}/MotionTest"
DYLD_LIBRARY_PATH="${lib}" "${temp}/MotionTest"
echo "MotionTest passed"
