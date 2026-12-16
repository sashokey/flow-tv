set -euo pipefail
native_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
python3 -B -Werror "${native_dir}/quality.py" "${native_dir}" native
native_warnings=(
    -Wall -Wextra -Werror -Wconversion -Wsign-conversion -Wshorten-64-to-32
    -Wcast-align -Wcast-qual -Wpointer-arith -Wnull-dereference
    -Warray-bounds -Warray-bounds-pointer-arithmetic -Wunsafe-buffer-usage
    -Wformat -Wformat-security -Wformat-pedantic -Wshadow -Wimplicit-fallthrough
    -Wconditional-uninitialized -Wdouble-promotion -Wfloat-equal
    -Wimplicit-int-conversion -Wunreachable-code -Wreturn-stack-address
    -Wnullable-to-nonnull-conversion -Wnullability-completeness -Wmissing-prototypes
    -Wcomma -Wimplicit-int-float-conversion -Wextra-semi -Wvla -Wshadow-all -Wundef
    -Wunreachable-code-aggressive -Wpointer-bool-conversion -Wtautological-constant-in-range-compare
    -Wmissing-variable-declarations -Wstrict-prototypes -Wthread-safety -Wconditional-type-mismatch
    -Wsizeof-array-div -Wsizeof-pointer-div -Wsuspicious-memaccess
)

compile_native() {
    "$@" "${native_warnings[@]}"
}

compile_cpp() {
    compile_native "$@" -std=c++20 -Wpedantic -Wformat=2 -Wold-style-cast -Wnon-virtual-dtor \
        -Woverloaded-virtual -Wzero-as-null-pointer-constant -Wswitch-enum
}
