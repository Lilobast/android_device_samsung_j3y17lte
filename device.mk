# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# LineageOS 24.0 first-boot set: display/GPU, storage and the HALs Android needs to reach the
# launcher, plus Wi-Fi/BT (SCSC mx140), audio and NFC. Radio, camera and sensors come later.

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

# Build host (24 GB WSL): soong analysis of the whole tree exceeded RAM + swap (~48 GB). Skip trees a
# j3y17lte image never builds (test suites, other SoCs/devices, ART run-test shards).
PRODUCT_SOURCE_ROOT_DIRS += \
    -hardware/qcom-caf \
    -hardware/qcom \
    -device/google \
    -device/google_car \
    -device/generic/goldfish \
    -device/generic/car

# Screen
TARGET_SCREEN_HEIGHT := 1280
TARGET_SCREEN_WIDTH := 720
PRODUCT_AAPT_CONFIG := normal
PRODUCT_AAPT_PREF_CONFIG := xhdpi
PRODUCT_AAPT_PREBUILT_DPI := xhdpi hdpi

# Overlays
DEVICE_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay
PRODUCT_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay-lineage

# GPU-cost overlays (rro_overlays): lighter Launcher blur, activity transitions without SurfaceFlinger edge
# extension
PRODUCT_PACKAGES += \
    J3Launcher3Overlay \
    J3TransitionsOverlay

# Init / fstab / ueventd
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/rootdir/etc/fstab.samsungexynos7570:$(TARGET_COPY_OUT_VENDOR)/etc/fstab.samsungexynos7570 \
    $(LOCAL_PATH)/rootdir/etc/fstab.samsungexynos7570:$(TARGET_COPY_OUT_RAMDISK)/fstab.samsungexynos7570 \
    $(LOCAL_PATH)/rootdir/etc/init.samsungexynos7570.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/hw/init.samsungexynos7570.rc \
    $(LOCAL_PATH)/rootdir/etc/ueventd.samsungexynos7570.rc:$(TARGET_COPY_OUT_VENDOR)/etc/ueventd.rc

# Graphics: Exynos gralloc0 (hardware/samsung_slsi-linaro/exynos/gralloc), HIDL allocator/mapper,
# 64-bit AIDL composer3 = drm_hwcomposer on the exynos7570 DRM driver (hwc/); GLES = Mesa Panfrost for both
# ABIs (mesa/, prebuilt from the Meson cross build); Vulkan = SwiftShader (vulkan.pastel) (vendor.prop)
PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator@2.0-impl \
    android.hardware.graphics.allocator@2.0-service \
    android.hardware.graphics.mapper@2.0-impl-2.1 \
    android.hardware.composer.hwc3-service.j3 \
    gralloc.exynos7570 \
    vulkan.pastel \
    libion \
    libion_exynos \
    libEGL_mesa \
    libGLESv1_CM_mesa \
    libGLESv2_mesa \
    libgallium_dri
$(call soong_config_set_bool,libion,legacy_impl,false)
PRODUCT_SOONG_NAMESPACES += $(LOCAL_PATH)/mesa
# Shader cache priming at boot stalls SurfaceFlinger on the single-core Mali-T720 (measured with SwiftShader first;
# kept off with Panfrost: the compile cost moves to first use instead of boot)
PRODUCT_SYSTEM_EXT_PROPERTIES += \
    service.sf.prime_shader_cache=0
# SurfaceFlinger keeps the stock SCHED_FIFO (it was off for SwiftShader, whose workers inherited RT priority and
# starved the system). With Panfrost and a CPU-bound UI (2026-12-05): app-launch jank 16 -> 8 %, recents +2 fps.
# Work-duration vsync model with a 20 ms SF window (app 16.7 ms): app + SF > 2 vsyncs, so apps get one more
# buffer of render-ahead (recents ~+1-2 fps; the stock phase offsets gave 16.7 + 15.7 ms).
PRODUCT_SYSTEM_EXT_PROPERTIES += \
    debug.sf.use_phase_offsets_as_durations=1 \
    debug.sf.late.sf.duration=20000000 \
    debug.sf.early.sf.duration=20000000 \
    debug.sf.earlyGl.sf.duration=20000000 \
    debug.sf.late.app.duration=16666666 \
    debug.sf.early.app.duration=16666666 \
    debug.sf.earlyGl.app.duration=16666666
# gralloc0 behind mapper 2.1: libui drops mapper 2/3 on API 36+ (require_gralloc4_or_newer) unless legacy_gralloc
$(call soong_config_set_bool,libui,legacy_gralloc,true)

# handheld_core_hardware minus android.hardware.bluetooth (declared with the Bluetooth block below): Android 17 system_server aborts
# when FEATURE_BLUETOOTH is declared without a Bluetooth service
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.opengles.aep.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.opengles.aep.xml \
    $(LOCAL_PATH)/configs/permissions/handheld_core_hardware.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/handheld_core_hardware.xml \
    frameworks/native/data/etc/android.hardware.touchscreen.multitouch.jazzhand.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.touchscreen.multitouch.jazzhand.xml

# Audio: LineageOS Samsung audio HAL (hardware/audio-hal-samsung-hardware) on the universal7570-cod9002x card,
# TFA9896 speaker amplifier module (hardware/amplifier, hardware/tfa98xx) with the stock Tfa9896.cnt container.
# audio.primary.default stays as a fallback; the loader picks audio.primary.<ro.product.board> first.
PRODUCT_PACKAGES += \
    android.hardware.audio.service \
    android.hardware.audio@7.0-impl \
    android.hardware.audio.effect@7.0-impl \
    audio.primary.universal7570 \
    audio_amplifier.universal7570 \
    audio.primary.default \
    audio.r_submix.default \
    audio.usb.default
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/audio/audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_configuration.xml \
    $(LOCAL_PATH)/configs/audio/mixer_paths.xml:$(TARGET_COPY_OUT_VENDOR)/etc/mixer_paths.xml \
    frameworks/av/services/audiopolicy/config/bluetooth_audio_policy_configuration_7_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/bluetooth_audio_policy_configuration_7_0.xml \
    $(LOCAL_PATH)/configs/audio/primary_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/primary_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/r_submix_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/r_submix_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/usb_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/usb_audio_policy_configuration.xml \
    $(LOCAL_PATH)/configs/audio/audio_policy_volumes.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_volumes.xml \
    $(LOCAL_PATH)/configs/audio/default_volume_tables.xml:$(TARGET_COPY_OUT_VENDOR)/etc/default_volume_tables.xml \
    frameworks/av/services/audiopolicy/config/surround_sound_configuration_5_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/surround_sound_configuration_5_0.xml
# ^ audio_policy_configuration.xml xi:includes it: if it's missing, the engine's legacy volume parse fails
#   (xmlXIncludeProcess < 0) and every stream falls back to a flat curve = full volume at every step.

# Security: software KeyMaster/Gatekeeper (no TEE driver on 4.19 yet)
PRODUCT_PACKAGES += \
    android.hardware.keymaster@4.1-service \
    android.hardware.gatekeeper@1.0-service.software

# Power: AIDL power HAL is mandatory in practice (system_server HintManagerService reads its SupportInfo)
PRODUCT_PACKAGES += \
    android.hardware.power-service.example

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

# USB: configfs gadget (init.samsungexynos7570.rc). No Type-C class on this micro-USB phone: the Lineage
# basic HAL reports one fixed device/sink port, without which Settings greys out the USB mode options.
PRODUCT_PACKAGES += \
    android.hardware.usb-service.basic
PRODUCT_VENDOR_PROPERTIES += \
    persist.sys.usb.config=none

# Proprietary files (the old 32-bit Mali-T720 GLES blob, unused since Mesa Panfrost: ro.hardware.egl=mesa)
$(call inherit-product, vendor/samsung/j3y17lte/j3y17lte-vendor.mk)

# Wi-Fi (SCSC mx140): firmware = stock /vendor/etc/wifi (mx140.bin + hcf), HAL/supplicant from source
PRODUCT_SOONG_NAMESPACES += \
    hardware/samsung_slsi/scsc_wifibt/wpa_supplicant_lib
PRODUCT_PACKAGES += \
    android.hardware.wifi-service \
    hostapd \
    wpa_supplicant \
    wpa_supplicant.conf
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.wifi.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.xml \
    frameworks/native/data/etc/android.hardware.wifi.direct.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.direct.xml \
    frameworks/native/data/etc/android.hardware.usb.accessory.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.usb.accessory.xml \
    $(LOCAL_PATH)/rootdir/etc/init.wifi.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.wifi.rc \
    $(LOCAL_PATH)/configs/wifi/wpa_supplicant_overlay.conf:$(TARGET_COPY_OUT_VENDOR)/etc/wifi/wpa_supplicant_overlay.conf \
    $(LOCAL_PATH)/configs/wifi/p2p_supplicant_overlay.conf:$(TARGET_COPY_OUT_VENDOR)/etc/wifi/p2p_supplicant_overlay.conf

# NFC: Samsung S3NRN81 on hsi2c_4 (kernel sec_nfc_j3 -> /dev/sec-nfc), LineageOS open-source Samsung HAL
# (hardware/samsung/nfc, HIDL 1.2). Firmware/RF registers/vendor conf from stock. The NFC apex ships a
# 64-bit-only JNI, so the NFC app needs the 64-bit-first ABI list (system.prop).
PRODUCT_PACKAGES += \
    android.hardware.nfc@1.2-service.samsung
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.nfc.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.nfc.xml \
    frameworks/native/data/etc/android.hardware.nfc.hce.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.nfc.hce.xml \
    frameworks/native/data/etc/android.hardware.nfc.hcef.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.nfc.hcef.xml \
    frameworks/native/data/etc/com.android.nfc_extras.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/com.android.nfc_extras.xml \
    $(LOCAL_PATH)/rootdir/etc/init.nfc.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.nfc.rc \
    $(LOCAL_PATH)/configs/nfc/libnfc-nci.conf:$(TARGET_COPY_OUT_VENDOR)/etc/libnfc-nci.conf \
    $(LOCAL_PATH)/configs/nfc/libnfc-sec-vendor.conf:$(TARGET_COPY_OUT_VENDOR)/etc/libnfc-sec-vendor.conf

# Samsung stock files, not in git (copyright Samsung/NXP): copy them from the stock J330FNXXS4CUD5 /system/vendor
#   etc/Tfa9896.cnt -> configs/audio/, etc/nfc/sec_s3nrn81_rfreg.bin and firmware/nfc/sec_s3nrn81_firmware.bin -> configs/nfc/
J3_STOCK_FILES := \
    configs/audio/Tfa9896.cnt:$(TARGET_COPY_OUT_VENDOR)/etc/Tfa9896.cnt \
    configs/nfc/sec_s3nrn81_rfreg.bin:$(TARGET_COPY_OUT_VENDOR)/etc/nfc/sec_s3nrn81_rfreg.bin \
    configs/nfc/sec_s3nrn81_firmware.bin:$(TARGET_COPY_OUT_VENDOR)/firmware/nfc/sec_s3nrn81_firmware.bin
PRODUCT_COPY_FILES += $(foreach f,$(J3_STOCK_FILES),$(if $(wildcard $(LOCAL_PATH)/$(firstword $(subst :, ,$(f)))),$(LOCAL_PATH)/$(f)))

# Vibrator: LDO16 motor exposed by the kernel (leds-j3-vib) as LED "vibrator" with the transient trigger,
# driven by libhardware's vibrator.default under Lineage's legacy AIDL wrapper.
PRODUCT_PACKAGES += \
    android.hardware.vibrator-service.legacy \
    vibrator.default

# Sensors: stock Samsung kernel drivers (K2HH accelerometer, GP2AP070S/STK3013 proximity, kernel drivers/sensors)
# as input devices, read by the sensors.j3 sub-HAL (sensors/) under the AOSP AIDL multihal.
PRODUCT_PACKAGES += \
    android.hardware.sensors-service.multihal \
    sensors.j3
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/sensors/hals.conf:$(TARGET_COPY_OUT_VENDOR)/etc/sensors/hals.conf \
    frameworks/native/data/etc/android.hardware.sensor.accelerometer.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.accelerometer.xml \
    frameworks/native/data/etc/android.hardware.sensor.proximity.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.proximity.xml

# Bluetooth (SCSC mx140): AOSP AIDL HCI HAL in H4 mode on the scsc_bt character device (vendor.ser.bt-uart,
# vendor.prop); the kernel driver boots the BT service and loads mx140_bt.hcf itself. These features need
# com.android.bluetooth enabled (system_server aborts on FEATURE_BLUETOOTH without the Bluetooth service).
PRODUCT_PACKAGES += \
    android.hardware.bluetooth-service.default
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.bluetooth.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth.xml \
    frameworks/native/data/etc/android.hardware.bluetooth_le.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth_le.xml

# Bluetooth audio: AIDL provider loaded by the (32-bit) audio HAL service + A2DP software path; no offload
PRODUCT_PACKAGES += \
    android.hardware.bluetooth.audio-impl \
    audio.bluetooth.default
PRODUCT_PRODUCT_PROPERTIES += \
    bluetooth.profile.a2dp.source.enabled=true \
    bluetooth.profile.avrcp.target.enabled=true \
    bluetooth.profile.hfp.ag.enabled=true \
    bluetooth.profile.gatt.enabled=true \
    bluetooth.profile.hid.device.enabled=true \
    bluetooth.profile.hid.host.enabled=true \
    bluetooth.profile.map.server.enabled=true \
    bluetooth.profile.opp.enabled=true \
    bluetooth.profile.pan.nap.enabled=true \
    bluetooth.profile.pan.panu.enabled=true \
    bluetooth.profile.pbap.server.enabled=true \
    ro.bluetooth.a2dp_offload.supported=false \
    persist.bluetooth.a2dp_offload.disabled=true

# Camera: torch only (no sensor driver yet). camera.universal7570 (camera/) exposes one back camera whose flash
# drives /sys/class/leds/flash, behind the LineageOS AIDL provider wrapper, so the Quick Settings flashlight works.
# Opening the camera fails (-ENODEV).
PRODUCT_PACKAGES += \
    android.hardware.camera.provider-service.lineage \
    camera.universal7570
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.camera.flash-autofocus.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.flash-autofocus.xml
