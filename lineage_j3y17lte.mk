# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0

$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)
$(call inherit-product, device/samsung/j3y17lte/device.mk)
$(call inherit-product, vendor/lineage/config/common_full_phone.mk)

PRODUCT_DEVICE := j3y17lte
PRODUCT_NAME := lineage_j3y17lte
PRODUCT_BRAND := samsung
PRODUCT_MODEL := SM-J330FN
PRODUCT_MANUFACTURER := samsung
PRODUCT_GMS_CLIENTID_BASE := android-samsung

# Use the stock fingerprint so apps/SafetyNet see a known device
PRODUCT_BUILD_PROP_OVERRIDES += \
    PRODUCT_NAME=j3y17ltexx \
    PRIVATE_BUILD_DESC="j3y17ltexx-user 9 PPR1.180610.011 J330FNXXS4CUD5 release-keys"
BUILD_FINGERPRINT := samsung/j3y17ltexx/j3y17lte:9/PPR1.180610.011/J330FNXXS4CUD5:user/release-keys
