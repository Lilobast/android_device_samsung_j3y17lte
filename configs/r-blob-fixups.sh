#!/bin/bash
# 18.1 blob fixups, run by scripts/42-build-18.1.sh in ~/los18 before every build (idempotent).
# Stock Pie blobs that need Pie's protobuf ABI get Pie's libprotobuf (VNDK v28 prebuilt) under a
# new name, so R's own libprotobuf in /system/lib (searched first) does not shadow it.
set -euo pipefail
T=${ANDROID_BUILD_TOP:-$HOME/los18}
V=$T/vendor/samsung/j3y17lte/proprietary/vendor/lib
VNDK28=$T/prebuilts/vndk/v28/arm/arch-arm-armv7-a-neon/shared/vndk-core
PATCHELF=$T/prebuilts/extract-tools/linux-x86/bin/patchelf-0_9

for k in full lite; do
  dst=$V/libprotobuf-cpp-$k-v28.so
  if [ ! -f "$dst" ]; then
    cp "$VNDK28/libprotobuf-cpp-$k.so" "$dst"
    "$PATCHELF" --set-soname "libprotobuf-cpp-$k-v28.so" "$dst"
  fi
done

fix_needed() { # <file> <old> <new>
  local f=$V/$1
  if "$PATCHELF" --print-needed "$f" | grep -qx "$2"; then
    "$PATCHELF" --replace-needed "$2" "$3" "$f"
    echo "fixup: $1: $2 -> $3"
  fi
}
fix_needed libsec-ril.so                     libprotobuf-cpp-full.so libprotobuf-cpp-full-v28.so
fix_needed libsec-ril-dsds.so                libprotobuf-cpp-full.so libprotobuf-cpp-full-v28.so
fix_needed libwebrtc_audio_preprocessing.so  libprotobuf-cpp-lite.so libprotobuf-cpp-lite-v28.so
fix_needed libwvhidl.so                      libprotobuf-cpp-lite.so libprotobuf-cpp-lite-v28.so
fix_needed mediadrm/libwvdrmengine.so        libprotobuf-cpp-lite.so libprotobuf-cpp-lite-v28.so
