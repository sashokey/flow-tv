set -euo pipefail
export PYTHONWARNINGS=error
export MACOSX_DEPLOYMENT_TARGET=27.0
export CGO_ENABLED=1
export CGO_CPPFLAGS="-include \"${PWD}/internal/platform/bridge.h\""
compiler_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "${compiler_dir}/native-warnings.sh"
export CC="\"${compiler_dir}/cgo-clang.sh\""
export CGO_CFLAGS="-O2 -fobjc-arc -Wall -Wextra -Werror"
export CGO_LDFLAGS="-framework AppKit -framework Foundation"
