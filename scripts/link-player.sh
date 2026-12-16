set -euo pipefail
export PYTHONWARNINGS=error
. "$(dirname "$0")/native-env.sh" "$1"
. "${root}/scripts/native-warnings.sh"
libs="$2/lib/armeabi-v7a"
mkdir -p "${libs}" "$2/assets"
python3 -B -Werror "${root}/opensvpflow/render.py" "${out}"
python3 -B -Werror "${root}/scripts/verify-engine.py" release "${out}"
python3 -B -Werror "${root}/scripts/quality.py" "${out}" toolchain
header=$(python3 -B -Werror "${root}/scripts/quality.py" "$3" jni)
compile_cpp "${target}-clang++" -include "${header}" -O3 -mfpu=neon -fPIC -shared -static-libstdc++ -Wl,--no-undefined \
    -Wl,-z,max-page-size=16384 -ffile-prefix-map="${root}"=. \
    -I"${out}/render" -isystem "${prefix}/include" -isystem "${out}/src/osvp/crates/svpflow-capi/include" \
    "${root}/android/native/player.cpp" -L"${out}/dist" -lmpv -lopen_svpflow -lsvpflow2_vs \
    -lGLESv3 -lEGL -landroid -ldl -o "${libs}/libflowtv.so"
llvm-strip --strip-unneeded "${libs}/libflowtv.so"
cp "${out}"/dist/lib{mpv,open_svpflow,svpflow1_vs,svpflow2_vs}.so "${libs}/"
cp -R "${out}/notices" "$2/assets/"
