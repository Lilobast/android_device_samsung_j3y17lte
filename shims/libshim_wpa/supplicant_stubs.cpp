// R no longer generates per-interface linkToDeath() for HIDL interfaces (only IBase has it).
// The stock Pie wpa_supplicant's ISupplicant implementation still references Pie's
// generated ISupplicant::linkToDeath; for a local (non-proxy) object that returned false.
#include <hidl/HidlSupport.h>
#include <hidl/Status.h>

namespace android {
namespace hardware {
namespace wifi {
namespace supplicant {
namespace V1_1 {

struct ISupplicant {
    ::android::hardware::Return<bool> linkToDeath(
            const ::android::sp<::android::hardware::hidl_death_recipient>& recipient,
            uint64_t cookie);
};

::android::hardware::Return<bool> ISupplicant::linkToDeath(
        const ::android::sp<::android::hardware::hidl_death_recipient>& /* recipient */,
        uint64_t /* cookie */) {
    return false;
}

}  // namespace V1_1
}  // namespace supplicant
}  // namespace wifi
}  // namespace hardware
}  // namespace android
