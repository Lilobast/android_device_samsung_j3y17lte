/*
 * The stock Pie wifi HAL (WifiChip::writeRingbufferFiles) closes a file descriptor that
 * belongs to a DIR*. Android 10+ fdsan aborts the process for that (it was only a warning
 * on Pie). This shim is preloaded into that binary only and turns fdsan off, as on Pie.
 */
#include <android/fdsan.h>

__attribute__((constructor)) static void shim_fdsan_off(void) {
    android_fdsan_set_error_level(ANDROID_FDSAN_ERROR_LEVEL_DISABLED);
}
