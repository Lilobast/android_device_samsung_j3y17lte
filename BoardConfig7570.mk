# Copyright (C) 2026 The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#
# hardware/samsung_slsi-linaro flags for the Exynos 7570 on Linux 4.19.
# Same family as hardware/samsung_slsi-linaro/config/BoardConfig7870.mk (gralloc0, dma-buf, ION),
# but the 4.19 kernel headers, no HWC1/fimg2d/scaler (display goes through the gralloc fb device).

TARGET_LINUX_KERNEL_VERSION := 4.19
TARGET_SOC_BASE := exynos7570
include hardware/samsung_slsi-linaro/config/BoardConfigCommon.mk

BOARD_USES_EXYNOS5_COMMON_GRALLOC := true
BOARD_USES_EXYNOS_GRALLOC_VERSION := 0
BOARD_USES_ALIGN_RESTRICTION := true
BOARD_USE_DMA_BUF := true
BOARD_USE_NON_CACHED_GRAPHICBUFFER := true

# No Exynos HWC library: graphics/base/Android.mk otherwise falls back to libhwc1 (per-SoC 7870 modules)
BOARD_HWC_VERSION := none
BOARD_USES_HWC_SERVICES := false
BOARD_HDMI_INCAPABLE := true
BOARD_USES_VIRTUAL_DISPLAY := false
