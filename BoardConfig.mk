# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# Samsung Galaxy J3 2017 (SM-J330F/FN/G), Exynos 7570 - LineageOS 24.0.
# arm64 + 32-bit secondary userspace, Linux 4.19 (j3-4.19 branch, prebuilt for now),
# vendor in /system/vendor (the stock layout has no usable vendor partition).

DEVICE_PATH := device/samsung/j3y17lte

# Platform
BOARD_VENDOR := samsung
TARGET_BOARD_PLATFORM := exynos7570
TARGET_SOC := exynos7570
TARGET_BOOTLOADER_BOARD_NAME := universal7570
TARGET_NO_BOOTLOADER := true
TARGET_NO_RADIOIMAGE := true

# Exynos OSS HAL flags (hardware/samsung_slsi-linaro): 7870 family settings on the 4.19 headers
include $(DEVICE_PATH)/BoardConfig7570.mk

# Architecture: Cortex-A53 x8, arm64 kernel, arm64 + arm userspace
TARGET_ARCH := arm64
TARGET_ARCH_VARIANT := armv8-a
TARGET_CPU_ABI := arm64-v8a
TARGET_CPU_VARIANT := cortex-a53
TARGET_CPU_VARIANT_RUNTIME := cortex-a53

TARGET_2ND_ARCH := arm
TARGET_2ND_ARCH_VARIANT := armv8-a
TARGET_2ND_CPU_ABI := armeabi-v7a
TARGET_2ND_CPU_ABI2 := armeabi
TARGET_2ND_CPU_VARIANT := cortex-a53
TARGET_2ND_CPU_VARIANT_RUNTIME := cortex-a53

# Kernel: Linux 4.19 (LineageOS exynos850 lineage-24.0 + Exynos 7570 port, branch j3-4.19).
# Prebuilt until the tree is wired as TARGET_KERNEL_SOURCE; the cmdline is CONFIG_CMDLINE
# (the Samsung bootloader replaces the boot.img cmdline).
TARGET_PREBUILT_KERNEL := $(DEVICE_PATH)-kernel/Image
TARGET_PREBUILT_KERNEL_HEADERS := true
BOARD_KERNEL_IMAGE_NAME := Image
BOARD_KERNEL_BASE := 0x10000000
BOARD_KERNEL_PAGESIZE := 2048
BOARD_MKBOOTIMG_ARGS := --kernel_offset 0x00008000 --ramdisk_offset 0x01000000 --tags_offset 0x00000100
# Samsung boot image: header v0 + DTBH dt image + SEANDROIDENFORCE (mkbootimg.mk, dtbhtool/)
BOARD_CUSTOM_BOOTIMG := true
BOARD_CUSTOM_BOOTIMG_MK := $(DEVICE_PATH)/mkbootimg.mk
TARGET_CUSTOM_DTBTOOL := dtbhtoolExynos
J3_PREBUILT_DTIMAGE := $(DEVICE_PATH)-kernel/dt.img

# Partitions (sizes read from an SM-J330FN)
BOARD_BOOTIMAGE_PARTITION_SIZE     := 33554432
BOARD_RECOVERYIMAGE_PARTITION_SIZE := 39845888
BOARD_SYSTEMIMAGE_PARTITION_SIZE   := 2785017856
BOARD_CACHEIMAGE_PARTITION_SIZE    := 19922944
BOARD_USERDATAIMAGE_PARTITION_SIZE := 12314476544
BOARD_CACHEIMAGE_FILE_SYSTEM_TYPE  := ext4
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := ext4
BOARD_FLASH_BLOCK_SIZE := 131072
TARGET_USERIMAGES_USE_EXT4 := true
TARGET_USERIMAGES_USE_F2FS := true
TARGET_COPY_OUT_VENDOR := system/vendor
BOARD_ROOT_EXTRA_FOLDERS := efs cpefs

# fstab: first-stage mount of /system comes from the DT (android,fstab); the rest from here
TARGET_RECOVERY_FSTAB := $(DEVICE_PATH)/rootdir/etc/recovery.fstab
TARGET_RECOVERY_PIXEL_FORMAT := "ABGR_8888"
BOARD_HAS_DOWNLOAD_MODE := true

# VINTF
DEVICE_MANIFEST_FILE := $(DEVICE_PATH)/configs/vintf/manifest.xml
DEVICE_MATRIX_FILE := $(DEVICE_PATH)/configs/vintf/compatibility_matrix.xml

# Graphics: Exynos gralloc0 + Mali-T720 (r28p0 blob) + HWC2 on the gralloc framebuffer device
# (fbdev emulation of the exynos DRM driver); no hwcomposer module
TARGET_USES_HWC2 := true
NUM_FRAMEBUFFER_SURFACE_BUFFERS := 3

# Properties
TARGET_SYSTEM_PROP += $(DEVICE_PATH)/system.prop
TARGET_VENDOR_PROP += $(DEVICE_PATH)/vendor.prop

# APEX: 4.19 has loop + dm-verity, real APEX

# Verified boot off (Samsung bootloader, no AVB)
BOARD_AVB_ENABLE := false

# SELinux (bring-up: the kernel keeps it permissive, j3_permissive=1)
BOARD_VENDOR_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/vendor
SELINUX_IGNORE_NEVERALLOWS := true

# Build: prebuilt blobs and duplicated rules from the bring-up
BUILD_BROKEN_DUP_RULES := true
BUILD_BROKEN_ELF_PREBUILT_PRODUCT_COPY_FILES := true
BUILD_BROKEN_PREBUILT_ELF_FILES := true

-include vendor/samsung/j3y17lte/BoardConfigVendor.mk
