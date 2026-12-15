set -eu
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
bash scripts/test-launch.sh
for test in CadenceTest PlaybackTest SurfaceTest; do
    clang++ -std=c++20 -Wall -Wextra -Werror "android/tests/$test.cpp" -o "$temp/$test"
    "$temp/$test"
    echo "$test passed"
done
src=android/src/local/flowtv/player
javac -cp "$ANDROID_JAR" -d "$temp" "$src"/{PlaybackControls,OverlayLayout,Lifetime,NetworkAccess}.java android/tests/{ControlsTest,OverlayLayoutTest,LifetimeTest,PermissionTest}.java
for test in ControlsTest OverlayLayoutTest LifetimeTest PermissionTest; do
    java -cp "$temp" "local.flowtv.player.$test"
done
bash scripts/test-deps.sh "$out"
python3 -B android/tests/package_test.py "$out"
