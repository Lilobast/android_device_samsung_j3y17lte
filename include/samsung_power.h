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

/*
 * Don't toggle sec_touchscreen/sec_touchkey "enabled" in setInteractive() (patch
 * src/patches-18.1/hardware_samsung/0001): enabling the touchscreen waits for the panel, which is only
 * powered on after setInteractive(true) returns, so every wake-up hung for 30 s with input blocked.
 * The touch driver already suspends with the display (fb notifier), as on stock.
 */
#define POWER_NO_INPUT_TOGGLE 1

/* Hold the Mali-T720 at 666 MHz for 1.5 s after touch/launch hints: with a
 * video on screen the stock HWC sends the shade and app layers to the GPU,
 * and the lowest DVFS steps make the shade stutter. */
#define GPU_BOOST_NODE "/sys/devices/11400000.mali/dvfs_min_lock"
/* 553, 666 and 830 MHz all run at 0.90 V: the top step finishes each frame sooner at little cost */
#define GPU_BOOST_FREQ "830"
#define GPU_BOOST_DURATION_MS 1500

/* Keep the CPU at 1144 MHz or more while an animation runs: 500 ms after a touch hint, a fling's
 * length (up to 3 s), 1.5 s from an app launch. The kernel's own touch booster covers only the
 * touch itself (+300 ms), boostpulse 80 ms. PM QoS device, so thermal limits still win. */
#define CPU_BOOST_NODE "/dev/cluster0_freq_min"
#define CPU_BOOST_FREQ 1144000
#define CPU_BOOST_DURATION_MS 500
#define CPU_BOOST_LAUNCH_MS 1500

#endif  // SAMSUNG_POWER_H
