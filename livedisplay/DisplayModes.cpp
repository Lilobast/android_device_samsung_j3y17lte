/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "DisplayModes-j3y17lte"

#include "DisplayModes.h"

#include <android-base/file.h>
#include <android-base/logging.h>
#include <android-base/parseint.h>
#include <android-base/strings.h>

#include <unistd.h>

#include <vector>

using ::android::base::ParseInt;
using ::android::base::ReadFileToString;
using ::android::base::Trim;
using ::android::base::WriteStringToFile;

namespace vendor {
namespace lineage {
namespace livedisplay {
namespace V2_0 {
namespace j3y17lte {

static constexpr const char* kModePath = "/sys/class/mdnie/mdnie/mode";
static constexpr const char* kDefaultPath = "/data/vendor/display/.displaymodedefault";

// Kernel enum MODE (decon_7570/panels/mdnie.h). On this panel MOVIE (3) uses
// the same table as AUTO (4), so it is not offered.
static constexpr int32_t kModeAuto = 4;

const std::map<int32_t, std::string> DisplayModes::kModeMap = {
    {0, "Dynamic"},
    {1, "Standard"},
    {2, "Natural"},
    {kModeAuto, "Adaptive"},
};

static bool readInt(const char* path, int32_t* value) {
    std::string contents;
    return ReadFileToString(path, &contents) && ParseInt(Trim(contents), value);
}

DisplayModes::DisplayModes() : mDefaultModeId(kModeAuto) {
    int32_t value;
    if (readInt(kDefaultPath, &value) && kModeMap.count(value)) {
        mDefaultModeId = value;
    }
    // The kernel starts in AUTO; restore the saved mode at boot.
    setDisplayMode(mDefaultModeId, false);
}

bool DisplayModes::isSupported() {
    return access(kModePath, R_OK | W_OK) == 0;
}

Return<void> DisplayModes::getDisplayModes(getDisplayModes_cb resultCb) {
    std::vector<DisplayMode> modes;
    for (const auto& entry : kModeMap) {
        modes.push_back({entry.first, entry.second});
    }
    resultCb(modes);
    return Void();
}

Return<void> DisplayModes::getCurrentDisplayMode(getCurrentDisplayMode_cb resultCb) {
    int32_t value;
    if (!readInt(kModePath, &value) || !kModeMap.count(value)) {
        value = mDefaultModeId;
    }
    resultCb({value, kModeMap.at(value)});
    return Void();
}

Return<void> DisplayModes::getDefaultDisplayMode(getDefaultDisplayMode_cb resultCb) {
    resultCb({mDefaultModeId, kModeMap.at(mDefaultModeId)});
    return Void();
}

Return<bool> DisplayModes::setDisplayMode(int32_t modeID, bool makeDefault) {
    if (!kModeMap.count(modeID)) {
        return false;
    }
    if (!WriteStringToFile(std::to_string(modeID), kModePath)) {
        PLOG(ERROR) << "Failed to write " << kModePath;
        return false;
    }
    if (makeDefault) {
        if (!WriteStringToFile(std::to_string(modeID), kDefaultPath)) {
            PLOG(ERROR) << "Failed to write " << kDefaultPath;
            return false;
        }
        mDefaultModeId = modeID;
    }
    return true;
}

}  // namespace j3y17lte
}  // namespace V2_0
}  // namespace livedisplay
}  // namespace lineage
}  // namespace vendor
