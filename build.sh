#!/bin/sh
set -e
NDK=${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
CC=$TC/aarch64-linux-android21-clang
[ -d ffmpeg ] || git clone --depth 1 -b n7.1 https://github.com/FFmpeg/FFmpeg.git ffmpeg
cd ffmpeg
./configure --prefix="$PWD/../out" --target-os=android --arch=aarch64 --enable-cross-compile \
  --cc="$CC" --ar="$TC/llvm-ar" --ranlib="$TC/llvm-ranlib" --nm="$TC/llvm-nm" --strip="$TC/llvm-strip" \
  --enable-pic --enable-small --disable-autodetect --disable-everything --disable-programs --disable-doc \
  --disable-network --disable-avdevice --disable-avfilter --disable-swresample --disable-postproc \
  --enable-decoder=h264,hevc --enable-parser=h264,hevc --enable-demuxer=mov,matroska,mpegts \
  --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb --enable-protocol=file
make -j"$(nproc)" install
cd ..
$CC -shared -fPIC -O2 vk.c -Iout/include -Lout/lib -lavformat -lavcodec -lswscale -lavutil \
  -landroid -lm -lz -Wl,-Bsymbolic -Wl,--gc-sections -Wl,-z,max-page-size=16384 -o libvk.so
$TC/llvm-strip libvk.so
SIZE=$(stat -c %s libvk.so)
echo "libvk.so: $SIZE bytes"
[ "$SIZE" -le 5242880 ] || { echo "Over 5 MB"; exit 1; }
