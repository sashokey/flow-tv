set -euo pipefail
export PYTHONWARNINGS=error
. "$(dirname "$0")/native-env.sh" "$1"
python3 -B -Werror "${root}/scripts/quality.py" "${out}" toolchain
python3 -B -Werror "${root}/scripts/edits.py" "${out}" verify
src="${out}/adjusted"
build="${out}/native"
mkdir -p "${build}" "${out}/stock" "${out}/dist" "${prefix}"
jobs=${FLOW_JOBS:-6}
relocate_metadata() {
    for metadata in "${prefix}"/lib/pkgconfig/*.pc; do
        sed -i '' "s|^prefix=/prefix$|prefix=\${pcfiledir}/../..|" "${metadata}"
    done
}
meson setup --fatal-meson-warnings "${build}/pkgconf" "${src}/pkgconf" --prefix="${out}/tools" --default-library=static --buildtype=release --wrap-mode=nofallback
ninja -C "${build}/pkgconf" -j "${jobs}" install

(
    mkdir "${build}/openssl"
    cd "${build}/openssl"
    perl "${src}/openssl/Configure" android-arm -D__ANDROID_API__=34 -fPIC no-shared no-tests no-apps \
        no-module no-dso no-docs --prefix=/prefix --libdir=lib
    grep -Fx 'CPPFLAGS=-D__ANDROID_API__=34' Makefile >/dev/null
    grep -Fx "CC=\$(CROSS_COMPILE)armv7a-linux-androideabi34-clang" Makefile >/dev/null
    python3 -B -Werror "${root}/scripts/edits.py" "${out}" verify
    make -j"${jobs}" CPPFLAGS= ARFLAGS=rcs build_libs
    make CPPFLAGS= ARFLAGS=rcs install_dev DESTDIR="${out}"
    relocate_metadata
)

(
    mkdir "${build}/ffmpeg"
    cd "${build}/ffmpeg"
    ../../adjusted/ffmpeg/configure --prefix=/prefix --enable-cross-compile --target-os=android --arch=arm \
        --cpu=armv7-a --cc="${target}-clang" --cxx="${target}-clang++" --ar=llvm-ar --nm=llvm-nm \
        --ranlib=llvm-ranlib --strip=llvm-strip --enable-pic --enable-neon --extra-cflags="-mfpu=neon -fPIC" \
        --disable-programs --disable-doc --disable-debug --disable-avdevice --enable-network --enable-openssl \
        --pkg-config=pkgconf --pkg-config-flags=--static --disable-autodetect --enable-jni --enable-mediacodec \
        --enable-zlib --disable-everything \
        --enable-protocol=file,pipe,fd,tcp,tls,http,https \
        --enable-demuxer=matroska,mov,mpegts,mpegvideo,mpegps,avi,hevc,h264,aac,ac3,flac,mp3,ogg,wav,webvtt,srt,ass \
        --enable-muxer=matroska,mp4,webvtt,srt,ass,null \
        --enable-parser=h264,hevc,vp8,vp9,av1,mpegvideo,mpeg4video,aac,ac3,opus,vorbis,mpegaudio,flac,dca,mlp \
        --enable-decoder=h264_mediacodec,hevc_mediacodec,vp8_mediacodec,vp9_mediacodec,av1_mediacodec,mpeg2_mediacodec,mpeg4_mediacodec,h264,hevc,vp9,aac,aac_latm,ac3,eac3,dca,truehd,vorbis,opus,flac,mp3,pcm_s16le,pcm_s24le,pcm_f32le,subrip,ass,webvtt,movtext,pgssub,dvdsub,png,mjpeg,rawvideo \
        --enable-encoder=pcm_s16le,png,ass,srt,webvtt,mjpeg,rawvideo \
        --enable-filter=abuffer,abuffersink,buffer,buffersink,aresample,aformat,format,scale,pad,crop,transpose,hflip,vflip,volume,atempo,pan,anull,null \
        --enable-bsf=hevc_mp4toannexb,h264_mp4toannexb,extract_extradata
    python3 -B -Werror "${root}/scripts/edits.py" "${out}" verify
    make -j"${jobs}"
    make install DESTDIR="${out}"
    relocate_metadata
)

cat > "${build}/arm.ini" <<EOF
[binaries]
c = '${target}-clang'
cpp = '${target}-clang++'
ar = 'llvm-ar'
strip = 'llvm-strip'
pkg-config = '${out}/tools/bin/pkgconf'
[properties]
needs_exe_wrapper = true
pkg_config_libdir = '${prefix}/lib/pkgconfig'
[host_machine]
system = 'android'
cpu_family = 'arm'
cpu = 'armv7a'
endian = 'little'
[built-in options]
c_args = ['-mfpu=neon','-fPIC','-I${prefix}/include','-I${src}/vulkan/include','-ffile-prefix-map=${out}=.']
cpp_args = ['-mfpu=neon','-fPIC','-I${prefix}/include','-I${src}/vulkan/include','-ffile-prefix-map=${out}=.']
c_link_args = ['-Wl,-z,max-page-size=16384','-L${prefix}/lib']
cpp_link_args = ['-Wl,-z,max-page-size=16384','-L${prefix}/lib']
EOF

cd "${build}"
build_library() {
    local package=$1
    shift
    python3 -B -Werror "${root}/scripts/edits.py" "${out}" verify
    meson setup --fatal-meson-warnings "${build}/${package}" "${src}/${package}" --cross-file=arm.ini --prefix=/prefix \
        --libdir=lib --buildtype=release --default-library=static --auto-features=disabled --wrap-mode=nofallback "$@"
    if [[ "${package}" == harfbuzz || "${package}" == placebo ]]; then
        python3 -B -Werror "${root}/scripts/edits.py" "${out}" headers "${package}"
    fi
    DESTDIR="${out}" ninja -C "${build}/${package}" -j "${jobs}" install
    relocate_metadata
}
build_library freetype -Dharfbuzz=disabled -Dzlib=internal
build_library fribidi -Ddocs=false -Dbin=false -Dtests=false
build_library harfbuzz -Dfreetype=enabled -Dtests=disabled -Dutilities=disabled -Dsubset=disabled -Draster=disabled -Dvector=disabled -Dgpu=disabled
build_library ass -Drequire-system-font-provider=false
build_library placebo -Ddemos=false -Dopengl=enabled
build_library mpv -Dcplayer=false -Dlibmpv=true -Dgl=disabled -Dgpl=false -Daudiotrack=enabled -Daaudio=enabled -Diconv=enabled -Dbuild-date=false

pkgconf --libs --static mpv > "${build}/mpv.libs"
link_mpv() {
    local library="$1/libmpv.so"
    shift
    "${target}-clang++" -shared -static-libstdc++ -Wl,-soname,libmpv.so -Wl,--no-undefined -Wl,-Bsymbolic \
        -Wl,-z,max-page-size=16384 -Wl,--whole-archive "${prefix}/lib/libmpv.a" -Wl,--no-whole-archive \
        "$@" -Wl,--start-group @"${build}/mpv.libs" -Wl,--end-group -laaudio -llog -ldl -o "${library}"
    llvm-strip --strip-unneeded "${library}"
}
link_mpv "${out}/stock"
python3 -B -Werror "${root}/scripts/decoder.py" "${out}"
python3 -B -Werror "${root}/scripts/decoder.py" "${out}" verify
make -C "${build}/ffmpeg" ECFLAGS="-I${src}/ffmpeg/libavcodec" flow/mediacodecdec_common.o
python3 -B -Werror "${root}/scripts/decoder.py" "${out}" verify
make -C "${build}/ffmpeg" ECFLAGS="-DHAVE_AV_CONFIG_H -I${src}/ffmpeg/libavformat" flow/seek.o
. "${root}/scripts/native-warnings.sh"
compile_cpp "${target}-clang++" -O3 -mfpu=neon -fPIC -ffile-prefix-map="${root}"=. -isystem "${prefix}/include" \
    -c "${root}/android/native/handoff.cpp" -o "${build}/handoff.o"
link_mpv "${out}/dist" "${build}/ffmpeg/flow/mediacodecdec_common.o" "${build}/ffmpeg/flow/seek.o" \
    "${build}/handoff.o" -Wl,--wrap=av_mediacodec_release_buffer
