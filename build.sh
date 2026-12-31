#!/bin/sh
set -e
ROOT=$PWD
NDK=${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
[ -d ffmpeg ] || git clone --depth 1 -b n7.1 https://github.com/FFmpeg/FFmpeg.git ffmpeg

for ABI in arm64-v8a armeabi-v7a x86 x86_64; do
  EXTRA=""
  case $ABI in
    arm64-v8a)   ARCH=aarch64; TRIPLE=aarch64-linux-android21 ;;
    armeabi-v7a) ARCH=arm;     TRIPLE=armv7a-linux-androideabi21; EXTRA="--cpu=armv7-a" ;;
    x86)         ARCH=x86;     TRIPLE=i686-linux-android21; EXTRA="--disable-asm" ;;
    x86_64)      ARCH=x86_64;  TRIPLE=x86_64-linux-android21 ;;
  esac
  CC=$TC/$TRIPLE-clang
  OUT=$ROOT/out/$ABI
  # Fast build first; fall back to the smaller, slower one only if it is over 5 MB
  for SMALL in "" "--enable-small"; do
  OUT=$ROOT/out/$ABI$SMALL
  mkdir -p "build/$ABI$SMALL" "dist/jniLibs/$ABI"
  cd "build/$ABI$SMALL"
  "$ROOT/ffmpeg/configure" --prefix="$OUT" --target-os=android --arch=$ARCH $EXTRA \
    --enable-cross-compile --cc="$CC" --ar="$TC/llvm-ar" --ranlib="$TC/llvm-ranlib" \
    --nm="$TC/llvm-nm" --strip="$TC/llvm-strip" --enable-pic $SMALL \
    --disable-autodetect --disable-everything --disable-programs --disable-doc \
    --disable-network --disable-avdevice --disable-avfilter --enable-swresample \
    --disable-postproc --enable-decoder=h264,hevc,aac,aac_latm,ac3,eac3,dca,truehd,opus,vorbis,mp3,flac,pcm_s16le,pcm_s24le --enable-parser=h264,hevc,aac,aac_latm,ac3,dca,mlp,opus,vorbis,mpegaudio,flac \
    --enable-demuxer=mov,matroska,mpegts \
    --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb --enable-protocol=file
  make -j"$(nproc)" install
  cd "$ROOT"
  SO=dist/jniLibs/$ABI/libxycmedia.so
  $CC -shared -fPIC -O2 vk.c -I"$OUT/include" -L"$OUT/lib" -lavformat -lavcodec -lswscale -lswresample -lavutil \
    -landroid -lm -lz -Wl,-Bsymbolic -Wl,--gc-sections -Wl,-z,max-page-size=16384 -o $SO
  $TC/llvm-strip $SO
  [ "$(stat -c %s $SO)" -gt 5242880 ] || break
  echo "$ABI: over 5 MB, rebuilding smaller"
  done
  SIZE=$(stat -c %s $SO)
  echo "$ABI: $SIZE bytes"
  [ "$SIZE" -le 5242880 ] || { echo "$ABI is over 5 MB"; exit 1; }
done
