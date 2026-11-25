/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.lineage.livedisplay@2.0-service.j3y17lte"

#include <android-base/logging.h>
#include <hidl/HidlTransportSupport.h>

#include "DisplayColorCalibration.h"
#include "DisplayModes.h"

using ::android::OK;
using ::android::sp;
using ::android::hardware::configureRpcThreadpool;
using ::android::hardware::joinRpcThreadpool;
using ::vendor::lineage::livedisplay::V2_0::j3y17lte::DisplayColorCalibration;
using ::vendor::lineage::livedisplay::V2_0::j3y17lte::DisplayModes;

int main() {
    sp<DisplayModes> displayModes = new DisplayModes();
    sp<DisplayColorCalibration> colorCalibration = new DisplayColorCalibration();

    configureRpcThreadpool(1, true /*callerWillJoin*/);

    // Register even if the node is not accessible: the manifest declares this
    // service, and LineageHardwareService blocks boot waiting for it.
    if (!displayModes->isSupported()) {
        LOG(ERROR) << "mDNIe mode node is not accessible; display modes will fail.";
    }
    if (displayModes->registerAsService() != OK) {
        LOG(ERROR) << "Could not register IDisplayModes.";
        return 1;
    }

    // Panel R/G/B gain (TD4100 C8h digital gamma, one block per channel): LiveDisplay night mode and colour
    // calibration run on the panel, so the screen stays HWC-composed. Always register what the manifest declares.
    if (!colorCalibration->isSupported()) {
        LOG(ERROR) << "mDNIe rgb_gain node is not accessible; color calibration will fail.";
    }
    if (colorCalibration->registerAsService() != OK) {
        LOG(ERROR) << "Could not register IDisplayColorCalibration.";
        return 1;
    }

    LOG(INFO) << "LiveDisplay HAL service is ready.";
    joinRpcThreadpool();
    return 1;  // should not be reached
}
