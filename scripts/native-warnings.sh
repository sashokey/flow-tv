set -euo pipefail
native_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
PYTHONPATH="$native_dir" python3 -B -Werror -c 'from inputs import ROOT, LOCK, check
path = "scripts/native-warnings.sh"
check(ROOT / path, LOCK["patchTools"][path])'
native_warnings=(
    -Wall -Wextra -Werror -Wconversion -Wsign-conversion -Wshorten-64-to-32
    -Wcast-align -Wcast-qual -Wpointer-arith -Wnull-dereference
    -Warray-bounds -Warray-bounds-pointer-arithmetic -Wunsafe-buffer-usage
    -Wformat -Wformat-security -Wformat-pedantic -Wshadow -Wimplicit-fallthrough
    -Wconditional-uninitialized -Wdouble-promotion -Wfloat-equal
    -Wimplicit-int-conversion -Wunreachable-code -Wreturn-stack-address
    -Wsizeof-array-div -Wsizeof-pointer-div -Wsuspicious-memaccess
)

compile_native() {
    "$@" "${native_warnings[@]}"
}
