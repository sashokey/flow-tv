set -eu
host=$(cd "$1/host" && pwd)
export GOROOT="$host/go" GOTOOLCHAIN=local GOENV=off GOWORK=off GOFLAGS=
export ANDROID_JAR="$host/android-37.2/android.jar"
export PATH="$GOROOT/bin:$host/android-37.0:$host/bin:$PATH"
test -s "$ANDROID_JAR"
for binary in "$GOROOT/bin/go" "$host/bin/rcodesign" "$host/android-37.0"/{aapt2,d8,apksigner,zipalign}; do
    test -x "$binary"
    test "$(command -v "${binary##*/}")" = "$binary"
done
