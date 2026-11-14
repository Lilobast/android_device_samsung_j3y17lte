/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "DisplayColorCalibration-j3y17lte"

#include "DisplayColorCalibration.h"

#include <android-base/file.h>
#include <android-base/logging.h>
#include <android-base/parseint.h>
#include <android-base/strings.h>

#include <unistd.h>

#include <algorithm>
#include <string>
#include <vector>

using ::android::base::ParseInt;
using ::android::base::ReadFileToString;
using ::android::base::Split;
using ::android::base::Trim;
using ::android::base::WriteStringToFile;

namespace vendor {
namespace lineage {
namespace livedisplay {
namespace V2_0 {
namespace j3y17lte {

static constexpr const char* kGainPath = "/sys/class/mdnie/mdnie/rgb_gain";
static constexpr int32_t kMin = 1;
static constexpr int32_t kMax = 255;

bool DisplayColorCalibration::isSupported() {
    return access(kGainPath, R_OK | W_OK) == 0;
}

Return<int32_t> DisplayColorCalibration::getMaxValue() {
    return kMax;
}

Return<int32_t> DisplayColorCalibration::getMinValue() {
    return kMin;
}

Return<void> DisplayColorCalibration::getCalibration(getCalibration_cb resultCb) {
    std::vector<int32_t> rgb;
    std::string contents;
    if (ReadFileToString(kGainPath, &contents)) {
        for (const std::string& value : Split(Trim(contents), " ")) {
            int32_t v;
            if (ParseInt(value, &v)) rgb.push_back(v);
        }
    }
    if (rgb.size() != 3) rgb = {kMax, kMax, kMax};
    resultCb(rgb);
    return Void();
}

Return<bool> DisplayColorCalibration::setCalibration(const hidl_vec<int32_t>& rgb) {
    if (rgb.size() != 3) {
        return false;
    }
    std::string contents;
    for (int32_t value : rgb) {
        if (!contents.empty()) contents += " ";
        contents += std::to_string(std::max(kMin, std::min(value, kMax)));
    }
    if (!WriteStringToFile(contents, kGainPath)) {
        PLOG(ERROR) << "Failed to write " << kGainPath;
        return false;
    }
    return true;
}

}  // namespace j3y17lte
}  // namespace V2_0
}  // namespace livedisplay
}  // namespace lineage
}  // namespace vendor
