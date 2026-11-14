/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "vendor.lineage.livedisplay@2.0-service.j3y17lte"

#include <android-base/logging.h>
#include <hidl/HidlTransportSupport.h>

#include "DisplayModes.h"

using ::android::OK;
using ::android::sp;
using ::android::hardware::configureRpcThreadpool;
using ::android::hardware::joinRpcThreadpool;
using ::vendor::lineage::livedisplay::V2_0::j3y17lte::DisplayModes;

int main() {
    sp<DisplayModes> displayModes = new DisplayModes();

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

    LOG(INFO) << "LiveDisplay HAL service is ready.";
    joinRpcThreadpool();
    return 1;  // should not be reached
}
