set -eu
export MACOSX_DEPLOYMENT_TARGET=27.0
export CGO_ENABLED=1
export CGO_CPPFLAGS="-include \"$PWD/internal/platform/bridge.h\""
export CGO_CFLAGS="-O2 -fobjc-arc"
export CGO_LDFLAGS="-framework AppKit -framework Foundation"
