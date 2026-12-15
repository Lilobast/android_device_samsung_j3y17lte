#!/bin/bash
# Refresh the Mesa Panfrost prebuilts (not in git).
#   ./update-prebuilts.sh meson [~/mesa-android]   from the Meson install prefixes (aarch64 + arm)
#   ./update-prebuilts.sh phone [serial]           from a phone running the tested build (adb root)
set -e
cd "$(dirname "$0")"
FILES="libgallium_dri.so egl/libEGL_mesa.so egl/libGLESv1_CM_mesa.so egl/libGLESv2_mesa.so"
mkdir -p prebuilt/lib/egl prebuilt/lib64/egl
case "$1" in
meson)
	D=${2:-$HOME/mesa-android}
	for f in $FILES; do
		b=$(basename $f)
		install -m 644 $(find $D/aarch64/prefix -name $b | head -1) prebuilt/lib64/$f
		install -m 644 $(find $D/arm/prefix -name $b | head -1) prebuilt/lib/$f
	done ;;
phone)
	S=${2:+-s $2}
	for a in lib lib64; do for f in $FILES; do adb $S pull /vendor/$a/$f prebuilt/$a/$f; done; done ;;
*)
	echo "usage: $0 meson [prefix-root] | phone [serial]"; exit 1 ;;
esac
md5sum prebuilt/*/*.so prebuilt/*/egl/*.so
