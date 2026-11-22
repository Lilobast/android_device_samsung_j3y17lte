/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 *
 * drm_hwcomposer legacy buffer-info getter for the Exynos gralloc0 module
 * (hardware/samsung_slsi-linaro/exynos/gralloc, private_handle_t in exynos/include/gralloc_priv.h).
 *
 * The 7570 DECON has no IOMMU, so only physically contiguous buffers can be scanned out. gralloc allocates
 * GRALLOC_USAGE_HW_FB buffers (SurfaceFlinger's client target) from the ION CMA heap "vframe_heap"; every other
 * buffer comes from the system heap and is composited by the GPU (client backend, vendor.prop).
 */

#include "BufferInfoExynos.h"

#include <drm/drm_fourcc.h>
#include <hardware/gralloc.h>

#include <cinttypes>

#include "bufferinfo/BufferInfo.h"
#include "bufferinfo/BufferInfoGetter.h"

namespace android::drm_hwcomposer {

LEGACY_BUFFER_INFO_GETTER(BufferInfoExynos);

namespace {

/* Head of the Exynos private_handle_t (native_handle header, 3 fds, ints). Same layout on arm and arm64. */
struct ExynosGrallocHandle {
  int version;
  int num_fds;
  int num_ints;
  int fd;
  int fd1;
  int fd2;
  int magic;
  int flags; /* gralloc usage */
  int size;
  int size1;
  int size2;
  int offset;
  int format; /* HAL_PIXEL_FORMAT_* */
  uint64_t internal_format __attribute__((aligned(8)));
  int framework_format;
  int width;
  int height;
  int stride; /* pixels */
  int vstride;
};

constexpr int kExynosGrallocMagic = 0x3141592;

}  // namespace

auto BufferInfoExynos::GetBoInfo(buffer_handle_t handle)
    -> std::optional<BufferInfo> {
  // NOLINTNEXTLINE(cppcoreguidelines-pro-type-reinterpret-cast)
  const auto *hnd = reinterpret_cast<const ExynosGrallocHandle *>(handle);
  if (hnd == nullptr || hnd->magic != kExynosGrallocMagic || hnd->fd < 0) {
    ALOGE("exynos getter: not an Exynos gralloc handle (fds %d ints %d magic 0x%x fd %d)",
          hnd ? hnd->num_fds : -1, hnd ? hnd->num_ints : -1,
          hnd ? hnd->magic : 0, hnd ? hnd->fd : -1);
    return {};
  }

  /*
   * Describe every buffer: the composer needs buffer info for each layer (no info -> BAD_LAYER for the whole
   * frame). Whether a buffer can be scanned out is decided when it is imported into DRM: scattered (system heap)
   * buffers fail the import on the IOMMU-less DECON and their layers fall back to client composition.
   */
  const uint32_t fmt = ConvertHalFormatToDrm(hnd->format);
  if (fmt == DRM_FORMAT_INVALID) {
    ALOGV("exynos getter: unsupported HAL format %d (fw %d)", hnd->format, hnd->framework_format);
    return {};
  }
  ALOGV("exynos getter: %dx%d stride %d format %d -> 0x%x fd %d usage 0x%x", hnd->width,
        hnd->height, hnd->stride, hnd->format, fmt, hnd->fd, hnd->flags);

  const uint32_t cpp =
      (fmt == DRM_FORMAT_RGB565 || fmt == DRM_FORMAT_BGR565) ? 2 : 4;

  BufferInfo bi{};
  bi.width = hnd->width;
  bi.height = hnd->height;
  bi.format = fmt;
  bi.prime_fds[0] = hnd->fd;
  bi.pitches[0] = hnd->stride * cpp;
  bi.offsets[0] = hnd->offset;
  bi.modifiers[0] = DRM_FORMAT_MOD_LINEAR;
  return bi;
}

}  // namespace android::drm_hwcomposer
