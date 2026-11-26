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

    // IDisplayColorCalibration is not registered on 18.1: the TD4100 C8h gain it drives only gives a faint tint
    // (even R/G/B = 255/26/26 looks slightly pink). Night colour comes from AOSP Night Light instead
    // (config_nightDisplayAvailable, SurfaceFlinger colour matrix). Kept in the tree for reference.
    (void)colorCalibration;

    LOG(INFO) << "LiveDisplay HAL service is ready.";
    joinRpcThreadpool();
    return 1;  // should not be reached
}
