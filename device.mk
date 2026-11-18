# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# LineageOS 24.0 first-boot set: display/GPU, storage and the HALs Android needs to reach the
# launcher. Radio, Wi-Fi/BT (SCSC mx140), audio codec, camera, sensors and NFC come later.

LOCAL_PATH := device/samsung/j3y17lte

# arm64 + 32-bit secondary
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit.mk)

# Launched with O (stock N -> O -> P)
PRODUCT_SHIPPING_API_LEVEL := 25

$(call inherit-product, $(SRC_TARGET_DIR)/product/languages_full.mk)

PRODUCT_SOONG_NAMESPACES += \
    $(LOCAL_PATH) \
    hardware/samsung \
    hardware/samsung_slsi-linaro/exynos \
    hardware/samsung_slsi-linaro/graphics

PRODUCT_CHARACTERISTICS := phone

# Screen
TARGET_SCREEN_HEIGHT := 1280
TARGET_SCREEN_WIDTH := 720
PRODUCT_AAPT_CONFIG := normal
PRODUCT_AAPT_PREF_CONFIG := xhdpi
PRODUCT_AAPT_PREBUILT_DPI := xhdpi hdpi

# Overlays
DEVICE_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay
PRODUCT_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay-lineage

# Init / fstab / ueventd
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/rootdir/etc/fstab.samsungexynos7570:$(TARGET_COPY_OUT_VENDOR)/etc/fstab.samsungexynos7570 \
    $(LOCAL_PATH)/rootdir/etc/init.samsungexynos7570.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/hw/init.samsungexynos7570.rc \
    $(LOCAL_PATH)/rootdir/etc/ueventd.samsungexynos7570.rc:$(TARGET_COPY_OUT_VENDOR)/etc/ueventd.rc

# Graphics: Exynos gralloc0 (hardware/samsung_slsi-linaro/exynos/gralloc), HIDL allocator/mapper,
# composer passthrough falling back to HWC2OnFbAdapter on the gralloc fb device, Mali-T720 blob
PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator@2.0-impl \
    android.hardware.graphics.allocator@2.0-service \
    android.hardware.graphics.mapper@2.0-impl-2.1 \
    android.hardware.graphics.composer@2.1-impl \
    android.hardware.graphics.composer@2.1-service \
    gralloc.exynos7570 \
    libion \
    libion_exynos
$(call soong_config_set_bool,libion,legacy_impl,false)

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.opengles.aep.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.opengles.aep.xml \
    frameworks/native/data/etc/handheld_core_hardware.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/handheld_core_hardware.xml \
    frameworks/native/data/etc/android.hardware.touchscreen.multitouch.jazzhand.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.touchscreen.multitouch.jazzhand.xml

# Audio: AOSP stub primary HAL + generic policy until the Samsung codec path is ported
PRODUCT_PACKAGES += \
    android.hardware.audio.service \
    android.hardware.audio@7.0-impl \
    android.hardware.audio.effect@7.0-impl \
    audio.primary.default \
    audio.r_submix.default \
    audio.usb.default
PRODUCT_COPY_FILES += \
    frameworks/av/services/audiopolicy/config/audio_policy_configuration_generic.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/primary_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/primary_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/r_submix_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/r_submix_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/usb_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/usb_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/audio_policy_volumes.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_volumes.xml \
    frameworks/av/services/audiopolicy/config/default_volume_tables.xml:$(TARGET_COPY_OUT_VENDOR)/etc/default_volume_tables.xml

# Security: software KeyMaster/Gatekeeper (no TEE driver on 4.19 yet)
PRODUCT_PACKAGES += \
    android.hardware.keymaster@4.1-service \
    android.hardware.gatekeeper@1.0-service.software

# Health (sec_battery power_supply nodes)
PRODUCT_PACKAGES += \
    android.hardware.health-service.samsung \
    android.hardware.health-service.samsung-recovery

PRODUCT_PACKAGES += \
    vndservicemanager

# Stock HIDL compat libs some vendor code still links against
PRODUCT_PACKAGES += \
    libhidltransport \
    libhidltransport.vendor \
    libhwbinder \
    libhwbinder.vendor

# Boot image: Samsung DTBH tools (dtbhtool/)
PRODUCT_HOST_PACKAGES += \
    dtbhtoolExynos \
    mkdtbhbootimg

# Keylayout (capacitive back / recents)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/keylayout/sec_touchkey.kl:$(TARGET_COPY_OUT_VENDOR)/usr/keylayout/sec_touchkey.kl \
    $(LOCAL_PATH)/configs/keylayout/gpio_keys.kl:$(TARGET_COPY_OUT_VENDOR)/usr/keylayout/gpio_keys.kl

# USB: the 4.19 bring-up kernel exposes a g_serial root shell; adb (configfs FunctionFS) later
PRODUCT_VENDOR_PROPERTIES += \
    persist.sys.usb.config=none

# Proprietary files (Mali-T720 GLES blob)
$(call inherit-product, vendor/samsung/j3y17lte/j3y17lte-vendor.mk)
