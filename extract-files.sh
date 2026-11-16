#!/bin/bash
#
# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# Usage: extract-files.sh <path to a stock J330FNXXS4CUD5 /system dump | adb>
# Source used for this tree: the SAMFW SM-J330FN XEF J330FNXXS4CUD5 firmware, system.img unpacked
# (scripts/02-extract-firmware.sh).
#

set -e

DEVICE=j3y17lte
VENDOR=samsung

# Load extract_utils and do some sanity checks
MY_DIR="${BASH_SOURCE%/*}"
if [[ ! -d "$MY_DIR" ]]; then MY_DIR="$PWD"; fi

ANDROID_ROOT="$MY_DIR"/../../..

HELPER="$ANDROID_ROOT"/tools/extract-utils/extract_utils.sh
if [ ! -f "$HELPER" ]; then
    echo "Unable to find helper script at $HELPER"
    exit 1
fi
source "$HELPER"

# Stock Pie blobs fixed up for Android 11
function blob_fixup() {
    case "${1}" in
        # Pie protobuf renamed so Android 11's own libprotobuf (same soname, newer ABI) doesn't shadow it
        vendor/lib/libprotobuf-cpp-full-v28.so)
            "${PATCHELF}" --set-soname "libprotobuf-cpp-full-v28.so" "${2}"
            ;;
        vendor/lib/libprotobuf-cpp-lite-v28.so)
            "${PATCHELF}" --set-soname "libprotobuf-cpp-lite-v28.so" "${2}"
            ;;
        vendor/lib/libsec-ril.so|vendor/lib/libsec-ril-dsds.so)
            "${PATCHELF}" --replace-needed "libprotobuf-cpp-full.so" "libprotobuf-cpp-full-v28.so" "${2}"
            ;;
        vendor/lib/libwebrtc_audio_preprocessing.so|vendor/lib/libwvhidl.so|vendor/lib/mediadrm/libwvdrmengine.so)
            "${PATCHELF}" --replace-needed "libprotobuf-cpp-lite.so" "libprotobuf-cpp-lite-v28.so" "${2}"
            ;;
    esac
}

# Initialize the helper
setup_vendor "${DEVICE}" "${VENDOR}" "${ANDROID_ROOT}" false true

extract "${MY_DIR}/proprietary-files.txt" "${1:-adb}"

bash "${MY_DIR}/setup-makefiles.sh"
