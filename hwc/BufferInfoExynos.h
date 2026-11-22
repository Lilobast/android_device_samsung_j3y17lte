/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#pragma once

#include <hardware/gralloc.h>

#include "bufferinfo/BufferInfoGetter.h"

namespace android::drm_hwcomposer {

class BufferInfoExynos : public LegacyBufferInfoGetter {
 public:
  using LegacyBufferInfoGetter::LegacyBufferInfoGetter;
  auto GetBoInfo(buffer_handle_t handle) -> std::optional<BufferInfo> override;
};

}  // namespace android::drm_hwcomposer
