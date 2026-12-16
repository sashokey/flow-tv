set -euo pipefail
export PYTHONWARNINGS=error
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
export root
out=$(cd "$1" && pwd)
export ANDROID_NDK_ROOT="${out}/tools/android-ndk-r30"
export PATH="${out}/tools/bin:${ANDROID_NDK_ROOT}/toolchains/llvm/prebuilt/darwin-x86_64/bin:${PATH}"
export PYTHONPATH="${out}/tools/python" PYTHONDONTWRITEBYTECODE=1
export CARGO_HOME="${out}/cargo"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER=armv7a-linux-androideabi34-clang
export PKG_CONFIG_LIBDIR="${out}/prefix/lib/pkgconfig"
export target=armv7a-linux-androideabi34
export prefix="${out}/prefix"
