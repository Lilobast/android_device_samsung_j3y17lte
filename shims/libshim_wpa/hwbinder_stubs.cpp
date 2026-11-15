// R: android::hardware::IPCThreadState::disableBackgroundScheduling(bool) was dropped from
// libhidlbase/libhwbinder; the stock Pie wpa_supplicant and hostapd still import it.
// Background scheduling is only a priority hint, so a no-op is safe.
namespace android {
namespace hardware {

class IPCThreadState {
  public:
    static void disableBackgroundScheduling(bool disable);
};

void IPCThreadState::disableBackgroundScheduling(bool /* disable */) {}

}  // namespace hardware
}  // namespace android
