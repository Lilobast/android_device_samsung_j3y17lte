# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0

LOCAL_PATH := device/samsung/j3y17lte

# Launched with O (stock went N -> O -> P); 32-bit only
PRODUCT_SHIPPING_API_LEVEL := 24

# Every HAL is declared in configs/vintf/manifest.xml (FCM target level 2 = the Pie vendor's HAL versions),
# so libhidl can rely on the manifest: no 1 s getService() sleep, no lookups of undeclared services.
# Must be the _OVERRIDE: build/make/core/config.mk recomputes PRODUCT_ENFORCE_VINTF_MANIFEST from it
# (or from PRODUCT_FULL_TREBLE, false here), discarding a plain assignment.
PRODUCT_ENFORCE_VINTF_MANIFEST_OVERRIDE := true
$(call inherit-product, $(SRC_TARGET_DIR)/product/languages_full.mk)

# Screen
TARGET_SCREEN_HEIGHT := 1280
TARGET_SCREEN_WIDTH := 720
PRODUCT_AAPT_CONFIG := normal
PRODUCT_AAPT_PREF_CONFIG := xhdpi
PRODUCT_AAPT_PREBUILT_DPI := xhdpi hdpi

# Overlays
DEVICE_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay
# Overrides of Lineage resources: product overlays win over device overlays, and this device.mk is
# inherited before vendor/lineage/config, so this list comes first (e.g. the 1280x1280 default wallpaper)
PRODUCT_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay-lineage

# Ramdisk (adapted from the stock J330FNXXS4CUD5 boot image)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/rootdir/etc/fstab.samsungexynos7570:root/fstab.samsungexynos7570 \
    $(LOCAL_PATH)/rootdir/etc/init.samsungexynos7570.rc:root/init.samsungexynos7570.rc \
    $(LOCAL_PATH)/rootdir/etc/init.samsungexynos7570.usb.rc:root/init.samsungexynos7570.usb.rc \
    $(LOCAL_PATH)/rootdir/etc/init.baseband.rc:root/init.baseband.rc \
    $(LOCAL_PATH)/rootdir/etc/ueventd.samsungexynos7570.rc:root/ueventd.samsungexynos7570.rc \
    $(LOCAL_PATH)/rootdir/bin/j3-simcount.sh:$(TARGET_COPY_OUT_VENDOR)/bin/j3-simcount.sh

# Stock system-side init scripts for RIL/GPS (moved to vendor)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/init/init.rilchip.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.rilchip.rc \
    $(LOCAL_PATH)/configs/init/init.rilcommon.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.rilcommon.rc \
    $(LOCAL_PATH)/configs/init/init.gpscommon.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.gpscommon.rc \
    $(LOCAL_PATH)/configs/init/android.hardware.media.omx@1.0-service.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/android.hardware.media.omx@1.0-service.j3y17lte.rc

# R host_init_verifier fixes for stock vendor rc files (these win over the vendor-mk copies: first entry wins)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/init/wifi.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/wifi.rc \
    $(LOCAL_PATH)/configs/init/icd.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/icd.rc \
    $(LOCAL_PATH)/configs/init/vendor.samsung.hardware.radio.configsvc@1.0-service.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/vendor.samsung.hardware.radio.configsvc@1.0-service.rc

# Open-source HALs replacing stock Samsung blobs (their stock copies are not in proprietary-files.txt):
# power with touch/launch boost (interactive boostpulse) + Lineage power profiles, backlight, vibrator
# (timed_output), AOSP health (sec_battery power_supply nodes). Device nodes: include/samsung_*.h
PRODUCT_PACKAGES += \
    android.hardware.power@1.0-service.exynos \
    android.hardware.light@2.0-service.samsung \
    android.hardware.vibrator@1.3-service.samsung \
    android.hardware.health@2.0-service

# Permissions not shipped by the stock vendor
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.camera.flash-autofocus.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.flash-autofocus.xml \
    frameworks/native/data/etc/android.hardware.camera.front.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.front.xml \
    frameworks/native/data/etc/android.software.midi.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.midi.xml

# Keylayout (capacitive back / recents)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/keylayout/sec_touchkey.kl:system/usr/keylayout/sec_touchkey.kl \
    $(LOCAL_PATH)/configs/keylayout/gpio_keys.kl:system/usr/keylayout/gpio_keys.kl

# Media codecs: stock lists with the MFC 1080p60 decode limits and honest
# software VP9 limits (no VP9 hardware on Exynos 7570) (configs/media)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/media/media_codecs.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs.xml \
    $(LOCAL_PATH)/configs/media/media_codecs_google_video.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_video.xml

# Audio: open-source Samsung audio HAL + TFA9896 amplifier module (see BoardConfig.mk), AOSP effects
PRODUCT_PACKAGES += \
    android.hardware.audio.service \
    android.hardware.audio@6.0-impl \
    android.hardware.audio.effect@6.0-impl \
    audio.primary.universal7570 \
    audio_amplifier.universal7570 \
    audio.a2dp.default \
    audio.r_submix.default \
    audio.usb.default \
    libaudiopreprocessing \
    libbundlewrapper \
    libdownmix \
    libdynproc \
    libeffectproxy \
    libldnhncr \
    libreverbwrapper \
    libtinycompress \
    libvisualizer
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/audio/audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_configuration.xml \
    $(LOCAL_PATH)/configs/audio/primary_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/primary_audio_policy_configuration.xml \
    $(LOCAL_PATH)/configs/audio/audio_policy_volumes.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_volumes.xml \
    $(LOCAL_PATH)/configs/audio/default_volume_tables.xml:$(TARGET_COPY_OUT_VENDOR)/etc/default_volume_tables.xml \
    $(LOCAL_PATH)/configs/audio/mixer_paths.xml:$(TARGET_COPY_OUT_VENDOR)/etc/mixer_paths.xml \
    frameworks/av/media/libeffects/data/audio_effects.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_effects.xml \
    frameworks/av/services/audiopolicy/config/a2dp_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/a2dp_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/r_submix_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/r_submix_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/usb_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/usb_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/surround_sound_configuration_5_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/surround_sound_configuration_5_0.xml

# AOSP libraries the stock vendor HALs link against but nothing in the
# LineageOS system pulls in (found with scripts/19-missing-libs.sh)
PRODUCT_PACKAGES += \
    android.hardware.nfc@1.0 \
    android.hardware.nfc@1.1 \
    android.hardware.radio@1.0 \
    android.hardware.radio@1.1 \
    android.hardware.radio@1.2 \
    android.hardware.radio.deprecated@1.0 \
    android.hardware.usb@1.0 \
    android.hardware.usb@1.1 \
    android.hardware.usb@1.0-service.basic \
    android.hardware.wifi.hostapd@1.0 \
    android.hardware.wifi.supplicant@1.0 \
    android.hardware.wifi.supplicant@1.1 \
    libxml2

# R merged libhidltransport/libhwbinder into libhidlbase; the stock Pie blobs still
# link against them (73/25 files): ship R's empty compat stubs. Also libs R no longer
# pulls in implicitly (scan: ~/los18 out vs NEEDED of every vendor ELF).
PRODUCT_PACKAGES += \
    libhidltransport \
    libhwbinder \
    android.hardware.soundtrigger@2.1 \
    vendor.lineage.livedisplay@2.0

# R builds these AOSP HAL impls itself; the stock Pie copies are dropped on 18.1
# (not extracted: absent from proprietary-files.txt)
PRODUCT_PACKAGES += \
    android.hardware.audio@2.0-impl \
    android.hardware.audio.effect@2.0-impl \
    android.hardware.soundtrigger@2.0-impl \
    camera.device@1.0-impl \
    camera.device@3.2-impl \
    camera.device@3.3-impl \
    camera.device@3.4-impl \
    camera.device@3.5-impl \
    android.hardware.keymaster@3.0-impl \
    libclearkeycasplugin

# DRM: AOSP default service and ClearKey from source; Widevine is stock
PRODUCT_PACKAGES += \
    android.hardware.drm@1.0-impl \
    android.hardware.drm@1.0-service \
    android.hardware.drm@1.3-service.clearkey


# Camera: AOSP legacy provider service loading the stock camera.universal7570
# module (stock relies on Samsung's own cameraserver instead)
PRODUCT_PACKAGES += \
    android.hardware.camera.provider@2.4-impl \
    android.hardware.camera.provider@2.4-service \
    Snap
# Only the HAL1 device is published (patches-18.1 hardware_interfaces 0003): the stock HAL3 crashes in
# configureStreams (QR reader, camera2 apps); camera2 then uses the framework legacy shim.
PRODUCT_PROPERTY_OVERRIDES += ro.vendor.camera.hal1_only=true
# Front LED (KTD2692) driven by the camera HIDL wrapper and the FrontFlashTile QS tile
PRODUCT_PROPERTY_OVERRIDES += ro.vendor.camera.front_flash_node=/sys/class/camera/flash/front_torch_flash
PRODUCT_PACKAGES += FrontFlashTile

# FM radio (S610 tuner, headset cable as antenna)
PRODUCT_PACKAGES += \
    FMRadio \
    libfmjni

# Lineage: touch/keys
PRODUCT_PACKAGES += \
    lineage.touch@1.0-service.samsung

# LiveDisplay: panel mDNIe display modes (livedisplay/)
PRODUCT_PACKAGES += \
    vendor.lineage.livedisplay@2.0-service.j3y17lte

# Wi-Fi (framework side; HAL/supplicant come from stock vendor)
PRODUCT_PACKAGES += \
    wificond \
    wifilogd

# Shims for stock vendor blobs
PRODUCT_PACKAGES += \
    libshim_gps \
    libshim_ril

# Wi-Fi / Bluetooth built from source (SCSC: hardware/samsung_slsi/scsc_wifibt, hardware/samsung_slsi/libbt);
# the stock configs (/vendor/etc/wifi/*.conf, firmware) and wlbtd/macloader stay
PRODUCT_PACKAGES += \
    android.hardware.wifi@1.0-service \
    wpa_supplicant \
    hostapd \
    android.hardware.bluetooth@1.0-impl \
    android.hardware.bluetooth@1.0-service \
    libbt-vendor

# OMX: R's AOSP service (loads the stock Exynos OMX plugin libstagefrighthw.so); the stock
# Pie service + its private libstagefright copies are not extracted (proprietary-files.txt).
# Our rc (configs/init, group graphics for the m2m scaler) is parsed before the AOSP one.
PRODUCT_PACKAGES += \
    android.hardware.media.omx@1.0-service

# Storage: the 3.18 kernel has sdcardfs, so R's vold mounts public volumes (SD card) through
# /system/bin/sdcard, which R no longer installs by default (vold waited forever:
# "Waiting for sdcardfs to spin up")
PRODUCT_PACKAGES += \
    sdcard

# HWC: the whole R composer stack (service + impl + hwc2on1adapter with the SolidColor fix,
# src/patches-18.1/hardware_interfaces/0001). Mixing the Pie impl with the R adapter corrupts
# memory (the impl allocates the adapter object with Pie's size); the stock copies are dropped.
PRODUCT_PACKAGES += \
    android.hardware.graphics.composer@2.1-impl \
    android.hardware.graphics.composer@2.1-service \
    libhwc2on1adapter

# Charger
PRODUCT_PACKAGES += \
    charger_res_images

# NFC: Samsung S3NRN81 (/dev/sec-nfc) with LineageOS's open-source Samsung NFC HAL (hardware/samsung/nfc).
# Firmware, RF registers and libnfc-sec-vendor.conf are stock data files.
# Only the J330FN has the chip: the NFC feature files sit in sku_nfc/, which Android 11 reads only
# when ro.boot.product.vendor.sku=nfc (set per model by init/init_j3y17lte.cpp).
PRODUCT_PACKAGES += \
    android.hardware.nfc@1.2-service.samsung \
    com.android.nfc_extras \
    NfcNci \
    Tag
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.nfc.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/sku_nfc/android.hardware.nfc.xml \
    frameworks/native/data/etc/android.hardware.nfc.hce.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/sku_nfc/android.hardware.nfc.hce.xml \
    frameworks/native/data/etc/android.hardware.nfc.hcef.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/sku_nfc/android.hardware.nfc.hcef.xml \
    frameworks/native/data/etc/com.android.nfc_extras.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/com.android.nfc_extras.xml \
    $(LOCAL_PATH)/configs/nfc/libnfc-nci.conf:system/etc/libnfc-nci.conf

# Sensors: stock Samsung kernel drivers (K2HH accelerometer, GP2AP070S/STK3013 proximity) as input devices,
# read by the open-source sensors.j3 sub-HAL (sensors/, from the 24.0 port) under the AOSP 2.1 multihal
PRODUCT_PACKAGES += \
    android.hardware.sensors@2.1-service.multihal \
    sensors.j3
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/sensors/hals.conf:$(TARGET_COPY_OUT_VENDOR)/etc/sensors/hals.conf \
    frameworks/native/data/etc/android.hardware.sensor.accelerometer.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.accelerometer.xml \
    frameworks/native/data/etc/android.hardware.sensor.proximity.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.proximity.xml

# Fully compiled like SystemUI and the launcher: otherwise their first screens run in the
# interpreter/JIT until the nightly dexopt has a profile
PRODUCT_DEXPREOPT_SPEED_APPS += \
    Contacts \
    Dialer \
    LatinIME \
    messaging \
    Settings

# Proprietary files
$(call inherit-product, vendor/samsung/j3y17lte/j3y17lte-vendor.mk)

# AOSP HIDL wrappers around the stock HALs (gatekeeper/keystore TEE modules
# and memtrack stay stock), built from source instead of Pie copies.
# The graphics allocator/mapper stay the stock Pie builds: the AOSP ones broke
# the camera (ion free failures) and made video playback stall the UI.
PRODUCT_PACKAGES += \
    android.hardware.configstore@1.1-service \
    android.hardware.gatekeeper@1.0-impl \
    android.hardware.gatekeeper@1.0-service \
    android.hardware.keymaster@3.0-service \
    android.hardware.memtrack@1.0-impl \
    android.hardware.memtrack@1.0-service \
    libsensorndkbridge \
    toolbox_vendor

# Feature permissions and Google codec lists from frameworks
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.bluetooth.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth.xml \
    frameworks/native/data/etc/android.hardware.bluetooth_le.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth_le.xml \
    frameworks/native/data/etc/android.hardware.location.gps.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.location.gps.xml \
    frameworks/native/data/etc/android.hardware.telephony.gsm.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.telephony.gsm.xml \
    frameworks/native/data/etc/android.software.ipsec_tunnels.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.ipsec_tunnels.xml \
    frameworks/native/data/etc/android.hardware.telephony.ims.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.telephony.ims.xml \
    frameworks/native/data/etc/android.hardware.touchscreen.multitouch.jazzhand.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.touchscreen.multitouch.jazzhand.xml \
    frameworks/native/data/etc/android.hardware.usb.accessory.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.usb.accessory.xml \
    frameworks/native/data/etc/android.hardware.usb.host.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.usb.host.xml \
    frameworks/native/data/etc/android.hardware.wifi.direct.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.direct.xml \
    frameworks/native/data/etc/android.hardware.wifi.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.xml \
    frameworks/native/data/etc/com.nxp.mifare.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/com.nxp.mifare.xml \
    frameworks/native/data/etc/handheld_core_hardware.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/handheld_core_hardware.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_audio.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_audio.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_telephony.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_telephony.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_video_le.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_video_le.xml

# VoLTE and VoWiFi (sources in ims/, synced by scripts/50-sync-ims-18.1.sh):
#  - PhhIms: phh's open-source IMS service (SIP over the carrier's IMS network, AMR audio through
#    AudioRecord/AudioTrack), backported to Android 11. Its overlay points the Phone app's
#    config_ims_mmtel_package at it; the IMS feature file above lets telephony bind it.
#  - Iwlan: Google's Android 12 IWLAN app (IKEv2/IPsec tunnel to the carrier's ePDG as an IWLAN data and
#    network service), backported to Android 11. The framework overlay points the wlan data/network
#    service resources at it.
PRODUCT_PACKAGES += \
    PhhIms \
    Iwlan
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/permissions/privapp-permissions-phhims.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/permissions/privapp-permissions-phhims.xml
