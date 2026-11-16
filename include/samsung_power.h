/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 *
 * hardware/samsung/hidl/power for the J3 2017: Exynos 7570 = one cluster of 4 Cortex-A53
 * (cpu0-3 share cpu0's cpufreq policy, interactive governor with boostpulse).
 */

#ifndef SAMSUNG_POWER_H
#define SAMSUNG_POWER_H

#include <string>
#include <vector>

static const std::vector<std::string> cpuSysfsPaths = {
    "/sys/devices/system/cpu/cpu0"
};

static const std::vector<std::string> cpuInteractivePaths = {
    "/sys/devices/system/cpu/cpu0/cpufreq/interactive"
};

#endif  // SAMSUNG_POWER_H
