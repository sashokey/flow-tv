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
for test in CadenceTest PlaybackTest SurfaceTest; do
    compile_native clang++ -std=c++20 -Wformat-nonliteral "android/tests/${test}.cpp" -o "${temp}/${test}"
    "${temp}/${test}"
    echo "${test} passed"
done
src=android/src/local/flowtv/player
bash scripts/java-check.sh "${out}" -d "${temp}" "${src}"/{PlaybackControls,OverlayLayout,Lifetime,NetworkAccess,Buffering}.java android/tests/{ControlsTest,OverlayLayoutTest,LifetimeTest,PermissionTest,BufferingTest}.java
for test in ControlsTest OverlayLayoutTest LifetimeTest PermissionTest BufferingTest; do
    java -cp "${temp}" "local.flowtv.player.${test}"
done
bash scripts/java-check.sh "${out}" -d "${temp}/frames" \
    "${src}/FrameSignals.java" android/tests/{HandlerThread,FrameSignalsTest}.java
java -cp "${temp}/frames" local.flowtv.player.FrameSignalsTest
bash scripts/test-deps.sh "${out}"
python3 -B -Werror android/tests/package_test.py "${out}"
