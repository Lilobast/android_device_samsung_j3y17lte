#
# Copyright (C) 2017-2026 The LineageOS Project
#
# SPDX-License-Identifier: Apache-2.0
#

# Boot and recovery image rules for the Galaxy J3 2017 (Exynos 7570).
#
# From device/samsung/universal7870-common/mkbootimg.mk @ lineage-24.0 (itself ported from
# hardware/samsung/mkbootimg.mk @ lineage-22.2): boot header v0 written by mkdtbhbootimg with the
# Samsung DTBH dt image appended, then the SEANDROIDENFORCE footer. Difference: the dt image is
# the prebuilt one packed with the 4.19 kernel (J3_PREBUILT_DTIMAGE, made by
# los24/scripts/tools/dtbh.py pack-dtbs), since the kernel is prebuilt too.

LOCAL_PATH := $(call my-dir)

MKDTBHBOOTIMG := $(HOST_OUT_EXECUTABLES)/mkdtbhbootimg$(HOST_EXECUTABLE_SUFFIX)

INSTALLED_DTIMAGE_TARGET := $(PRODUCT_OUT)/dt.img

$(INSTALLED_DTIMAGE_TARGET): $(J3_PREBUILT_DTIMAGE)
	$(call pretty,"Target dt image: $@")
	$(hide) cp $< $@
	$(hide) chmod a+r $@

.PHONY: dtimage
dtimage: $(INSTALLED_DTIMAGE_TARGET)

$(INSTALLED_BOOTIMAGE_TARGET): $(MKDTBHBOOTIMG) $(INSTALLED_RAMDISK_TARGET) $(INSTALLED_DTIMAGE_TARGET) $(INSTALLED_KERNEL_TARGET)
	$(call pretty,"Target boot image: $@")
	$(hide) $(MKDTBHBOOTIMG) \
		--kernel $(call bootimage-to-kernel,$@) \
		$(INTERNAL_BOOTIMAGE_ARGS) \
		--dt $(INSTALLED_DTIMAGE_TARGET) \
		$(BOARD_MKBOOTIMG_ARGS) \
		--output $@
	$(hide) echo -n "SEANDROIDENFORCE" >> $@
	$(hide) $(call assert-max-image-size,$@,$(BOARD_BOOTIMAGE_PARTITION_SIZE))
	@echo "Made boot image: $@"

$(INSTALLED_RECOVERYIMAGE_TARGET): $(MKDTBHBOOTIMG) $(recovery_ramdisk) $(recovery_kernel) $(INSTALLED_DTIMAGE_TARGET)
	$(call pretty,"Target recovery image: $@")
	$(hide) $(MKDTBHBOOTIMG) \
		$(INTERNAL_RECOVERYIMAGE_ARGS) \
		--dt $(INSTALLED_DTIMAGE_TARGET) \
		$(BOARD_MKBOOTIMG_ARGS) \
		--output $@
	$(hide) echo -n "SEANDROIDENFORCE" >> $@
	$(hide) $(call assert-max-image-size,$@,$(BOARD_RECOVERYIMAGE_PARTITION_SIZE))
	@echo "Made recovery image: $@"
