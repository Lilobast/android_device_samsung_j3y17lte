/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <vendor/lineage/livedisplay/2.0/IDisplayColorCalibration.h>

namespace vendor {
namespace lineage {
namespace livedisplay {
namespace V2_0 {
namespace j3y17lte {

using ::android::hardware::hidl_vec;
using ::android::hardware::Return;
using ::android::hardware::Void;

// Panel R/G/B gain (TD4100 C8h) through the kernel mdnie rgb_gain node.
class DisplayColorCalibration : public IDisplayColorCalibration {
  public:
    bool isSupported();

    Return<int32_t> getMaxValue() override;
    Return<int32_t> getMinValue() override;
    Return<void> getCalibration(getCalibration_cb resultCb) override;
    Return<bool> setCalibration(const hidl_vec<int32_t>& rgb) override;
};

}  // namespace j3y17lte
}  // namespace V2_0
}  // namespace livedisplay
}  // namespace lineage
}  // namespace vendor
