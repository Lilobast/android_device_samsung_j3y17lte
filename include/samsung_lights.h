/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 *
 * hardware/samsung/hidl/light for the J3 2017: TD4100 panel backlight only
 * (no notification LED, the capacitive keys have no backlight).
 */

#ifndef SAMSUNG_LIGHTS_H
#define SAMSUNG_LIGHTS_H

#define PANEL_BRIGHTNESS_NODE "/sys/class/backlight/panel/brightness"
/*
 * max_brightness is EXTEND_BRIGHTNESS (306, outdoor boost) while the driver caps UI values at 255,
 * so the HAL must not rescale 0..255 against it: point it at a node that doesn't exist (default 255).
 */
#define PANEL_MAX_BRIGHTNESS_NODE "/sys/class/backlight/panel/max_brightness_ui_unused"

#define LED_ADJUSTMENT_R 1.0
#define LED_ADJUSTMENT_G 1.0
#define LED_ADJUSTMENT_B 1.0

#define LED_BRIGHTNESS_BATTERY 255
#define LED_BRIGHTNESS_NOTIFICATION 255
#define LED_BRIGHTNESS_ATTENTION 255

#endif  // SAMSUNG_LIGHTS_H
