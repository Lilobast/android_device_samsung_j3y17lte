# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# Samsung Galaxy J3 2017 (SM-J330F/FN/G), Exynos 7570.
# 32-bit userspace + arm64 kernel, no vendor partition (/system/vendor).
# The stock Pie /system/vendor HAL services are reused (see proprietary-files.txt).

DEVICE_PATH := device/samsung/j3y17lte

# One build for all J3 2017 variants: init/init_j3y17lte.cpp sets the model and SIM count
TARGET_INIT_VENDOR_LIB := //$(DEVICE_PATH):libinit_j3y17lte
TARGET_RECOVERY_DEVICE_MODULES := libinit_j3y17lte
# Install-time checks (model, stock firmware version); NFC per model is handled at runtime
TARGET_RELEASETOOLS_EXTENSIONS := $(DEVICE_PATH)

# FM radio: LineageOS FMRadio with the S610 JNI in fmradio/ (skips the app's MediaTek JNI)
BOARD_HAVE_SLSI_FM := true

# Platform
BOARD_VENDOR := samsung
TARGET_BOARD_PLATFORM := exynos5
TARGET_SOC := exynos7570
TARGET_BOOTLOADER_BOARD_NAME := universal7570
TARGET_NO_BOOTLOADER := true
TARGET_NO_RADIOIMAGE := true

# Architecture (stock abilist: armeabi-v7a,armeabi only)
TARGET_ARCH := arm
TARGET_ARCH_VARIANT := armv8-a
TARGET_CPU_ABI := armeabi-v7a
TARGET_CPU_ABI2 := armeabi
TARGET_CPU_VARIANT := cortex-a53
TARGET_USES_64_BIT_BINDER := true

# Kernel (3.18.91, same base as stock J330FNXXS4CUD5)
TARGET_KERNEL_SOURCE := kernel/samsung/exynos7570
TARGET_KERNEL_CONFIG := exynos7570-j3y17lte_defconfig
TARGET_KERNEL_ARCH := arm64
TARGET_KERNEL_HEADER_ARCH := arm64
TARGET_KERNEL_CROSS_COMPILE_PREFIX := aarch64-linux-android-
# 32-bit target: the arm64 GCC 4.9 is not on PATH, point at it explicitly (stock used GCC 4.9)
KERNEL_TOOLCHAIN := $(shell pwd)/prebuilts/gcc/$(HOST_OS)-x86/aarch64/aarch64-linux-android-4.9/bin
BOARD_KERNEL_IMAGE_NAME := Image
BOARD_KERNEL_BASE := 0x10000000
BOARD_KERNEL_PAGESIZE := 2048
BOARD_KERNEL_CMDLINE :=
# 18.1 bring-up: permissive on non-user builds (init honours it only on debuggable builds).
# The Samsung bootloader drops the boot.img cmdline, so the kernel appends it (CMDLINE_EXTEND).
ifneq ($(TARGET_BUILD_VARIANT),user)
ifneq ($(J3_ENFORCING),1)
TARGET_KERNEL_ADDITIONAL_CONFIG := j3y17lte_bringup.config
endif
endif
BOARD_MKBOOTIMG_ARGS := --kernel_offset 0x00008000 --ramdisk_offset 0x01000000 --tags_offset 0x00000100
# Samsung DT image (dtbh) appended as a separate section + SEANDROIDENFORCE footer
BOARD_CUSTOM_BOOTIMG_MK := hardware/samsung/mkbootimg.mk
BOARD_KERNEL_SEPARATED_DT := true
TARGET_CUSTOM_DTBTOOL := dtbhtoolExynos
# DTBH values verified against the stock boot.img dt section (v2, 0x50a6/0x217584da)
TARGET_SPECIFIC_HEADER_PATH := $(DEVICE_PATH)/include

# Partitions: real sizes read from an SM-J330FN with blockdev (the CIS_SER PIT in the firmware zip is different)
BOARD_BOOTIMAGE_PARTITION_SIZE     := 33554432
BOARD_RECOVERYIMAGE_PARTITION_SIZE := 39845888
BOARD_SYSTEMIMAGE_PARTITION_SIZE   := 2785017856
BOARD_CACHEIMAGE_PARTITION_SIZE    := 19922944
BOARD_USERDATAIMAGE_PARTITION_SIZE := 12314476544
BOARD_CACHEIMAGE_FILE_SYSTEM_TYPE  := ext4
BOARD_FLASH_BLOCK_SIZE := 131072
TARGET_USERIMAGES_USE_EXT4 := true
TARGET_USERIMAGES_USE_F2FS := true
TARGET_USES_MKE2FS := true
TARGET_EXFAT_DRIVER := sdfat
# No vendor partition: vendor files live in /system/vendor
TARGET_COPY_OUT_VENDOR := system/vendor
# R: / is the read-only system image (root layout), so init can no longer mkdir/symlink there
BOARD_ROOT_EXTRA_FOLDERS := efs cpefs preload
BOARD_ROOT_EXTRA_SYMLINKS := /data/app:/factory

# Init / fstab
TARGET_RECOVERY_FSTAB := $(DEVICE_PATH)/rootdir/etc/recovery.fstab
TARGET_RECOVERY_PIXEL_FORMAT := "ABGR_8888"
BOARD_HAS_DOWNLOAD_MODE := true

# Treble-style HAL setup on a non-Treble device
DEVICE_MANIFEST_FILE := $(DEVICE_PATH)/configs/vintf/manifest.xml
DEVICE_MATRIX_FILE := $(DEVICE_PATH)/configs/vintf/compatibility_matrix.xml
PRODUCT_FULL_TREBLE_OVERRIDE := false
BOARD_VNDK_RUNTIME_DISABLE := true

# Graphics (stock HWC2/gralloc HIDL services)
TARGET_USES_HWC2 := true
NUM_FRAMEBUFFER_SURFACE_BUFFERS := 3
OVERRIDE_RS_DRIVER := libRSDriverArm.so

# Audio: use the stock XML policy (/vendor/etc/audio_policy_configuration.xml).
# Without this Pie falls back to a built-in 44.1 kHz default the codec rejects.
USE_XML_AUDIO_POLICY_CONF := 1

# Audio: open-source Samsung audio HAL (hardware/audio-hal-samsung-hardware, from the 24.0 port) on the
# universal7570-cod9002x card, TFA9896 speaker amplifier (hsi2c_0, address 0x34) through the open TFA
# library with the stock Tfa9896.cnt container, call audio through the open RIL client (libvndsecril-client)
TARGET_AUDIOHAL_VARIANT := samsung-exynos7570
TARGET_SECRIL_VARIANT := samsung-exynos7570
BOARD_USE_VNDSECRIL := true
# The stock Pie RIL serves the VND_Multiclient socket
TARGET_USES_VND_SECRIL := true
BOARD_USE_SPKAMP := true
TARGET_BOARD_TFA_MODEL := 9896

# Bluetooth (SCSC mx140): AOSP bluetooth@1.0 HAL + open-source libbt-vendor (hardware/samsung_slsi/libbt)
BOARD_HAVE_BLUETOOTH := true
BOARD_HAVE_BLUETOOTH_SLSI := true
BOARD_BLUETOOTH_BDROID_BUILDCFG_INCLUDE_DIR := $(DEVICE_PATH)/bluetooth
# Wi-Fi (SCSC mx140): AOSP wifi HAL with libwifi-hal-slsi, AOSP wpa_supplicant/hostapd with lib_driver_cmd_slsi
# (hardware/samsung_slsi/scsc_wifibt) instead of the stock binaries and their shims
BOARD_WLAN_DEVICE := slsi
WPA_SUPPLICANT_VERSION := VER_0_8_X
BOARD_WPA_SUPPLICANT_DRIVER := NL80211
BOARD_WPA_SUPPLICANT_PRIVATE_LIB := lib_driver_cmd_slsi
BOARD_HOSTAPD_DRIVER := NL80211
BOARD_HOSTAPD_PRIVATE_LIB := lib_driver_cmd_slsi
WIFI_HIDL_UNIFIED_SUPPLICANT_SERVICE_RC_ENTRY := true
WIFI_DRIVER_FW_PATH_PARAM := "/sys/module/scsc_wlan/parameters/firmware_path"

# RIL: stock vendor rild + libsec-ril (HIDL radio 1.2)
BOARD_PROVIDES_RILD := true
BOARD_PROVIDES_LIBRIL := true
ENABLE_VENDOR_RIL_SERVICE := true

# Charger
BOARD_CHARGER_ENABLE_SUSPEND := true
BOARD_CHARGING_MODE_BOOTING_LPM := /sys/class/power_supply/battery/batt_lp_charging

# Shims for stock vendor blobs (see shims/)
TARGET_LD_SHIM_LIBS += \
    /vendor/bin/hw/gpsd|libshim_gps.so \
    /vendor/lib/libsec-ril.so|libshim_ril.so \
    /vendor/lib/libsec-ril-dsds.so|libshim_ril.so

# Lineage hardware
BOARD_HARDWARE_CLASS += hardware/samsung/lineagehw

# Vendor blobs are from the stock J330FNXXS4CUD5 firmware (2021-04-01 patch level)
VENDOR_SECURITY_PATCH := 2021-04-01

# Properties
TARGET_SYSTEM_PROP += $(DEVICE_PATH)/system.prop
BOARD_PROPERTY_OVERRIDES_SPLIT_ENABLED := true

# APEX: kernel 3.18 has no loop/dm-verity APEX support -> flattened APEX
TARGET_FLATTEN_APEX := true

# Stock /system libs (PRODUCT_COPY_FILES) intentionally replace some AOSP module outputs
BUILD_BROKEN_DUP_RULES := true
# Stock prebuilt modules (e.g. libril) do not list their DT_NEEDED libs
BUILD_BROKEN_PREBUILT_ELF_FILES := true

# SELinux: enforcing (policy = sepolicy/ported + sepolicy/*.te)
BOARD_SEPOLICY_DIRS += \
    $(DEVICE_PATH)/sepolicy \
    $(DEVICE_PATH)/sepolicy/ported
# 18.1 bring-up: the ported Pie policy still breaks some R neverallows (not allowed in user builds)
ifneq ($(TARGET_BUILD_VARIANT),user)
SELINUX_IGNORE_NEVERALLOWS := true
endif

# Verified boot off (Samsung bootloader, no AVB)
BOARD_AVB_ENABLE := false

# Recovery (TWRP builds from the same tree)
ifeq ($(RECOVERY_VARIANT),twrp)
TW_THEME := portrait_hdpi
TW_BRIGHTNESS_PATH := "/sys/class/backlight/panel/brightness"
TW_MAX_BRIGHTNESS := 255
TW_NO_REBOOT_BOOTLOADER := true
TW_HAS_DOWNLOAD_MODE := true
TW_EXCLUDE_SUPERSU := true
TW_INCLUDE_NTFS_3G := true
endif

-include vendor/samsung/j3y17lte/BoardConfigVendor.mk
