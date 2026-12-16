/*
 * FM radio JNI (com.android.fmradio.FmNative) for the Samsung S610 FM tuner of the Exynos 7570.
 *
 * The S610 driver is a V4L2 radio device (/dev/radio0): opening it powers the tuner up, closing it
 * powers it down. Frequencies go through VIDIOC_S/G_FREQUENCY in units of kHz * 16000 (FAC_VALUE in
 * radio-s610.c), seeks through VIDIOC_S_HW_FREQ_SEEK (spacing in Hz). The demodulated audio reaches
 * the AUDMIXER and is captured by the audio HAL (AUDIO_DEVICE_IN_FM_TUNER), so this library only
 * drives the tuner. The app works in MHz (float) and "stations" of MHz * 10 (short).
 * RDS is not implemented.
 */

#define LOG_TAG "FmS610"

#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <atomic>
#include <vector>

#include <jni.h>
#include <linux/videodev2.h>
#include <log/log.h>

#define FM_DEVICE "/dev/radio0"
#define FAC_VALUE 16000u                   /* driver frequency unit: kHz * FAC_VALUE */
#define SPACING_HZ 100000u                 /* 100 kHz channel raster */
#define BAND_LOW_KHZ 87500u
#define BAND_HIGH_KHZ 108000u
#define V4L2_CID_S610_BASE (0x00980900 + 0x1070)
#define V4L2_CID_S610_SEEK_CANCEL (V4L2_CID_S610_BASE + 0x08)

static int sFd = -1;
static std::atomic<bool> sStopScan{false};

static bool setCtrl(uint32_t id, int32_t value) {
    struct v4l2_control ctrl = {.id = id, .value = value};
    if (ioctl(sFd, VIDIOC_S_CTRL, &ctrl) < 0) {
        ALOGE("VIDIOC_S_CTRL 0x%x=%d: %s", id, value, strerror(errno));
        return false;
    }
    return true;
}

static bool setFreqKhz(uint32_t khz) {
    struct v4l2_frequency f;
    memset(&f, 0, sizeof(f));
    f.tuner = 0;
    f.type = V4L2_TUNER_RADIO;
    f.frequency = khz * FAC_VALUE;
    if (ioctl(sFd, VIDIOC_S_FREQUENCY, &f) < 0) {
        ALOGE("VIDIOC_S_FREQUENCY %u kHz: %s", khz, strerror(errno));
        return false;
    }
    return true;
}

static uint32_t getFreqKhz() {
    struct v4l2_frequency f;
    memset(&f, 0, sizeof(f));
    f.tuner = 0;
    f.type = V4L2_TUNER_RADIO;
    if (ioctl(sFd, VIDIOC_G_FREQUENCY, &f) < 0) {
        ALOGE("VIDIOC_G_FREQUENCY: %s", strerror(errno));
        return 0;
    }
    return f.frequency / FAC_VALUE;
}

/* Hardware seek from the current frequency; returns the new frequency in kHz, 0 on failure. */
static uint32_t seekKhz(bool up, bool wrap) {
    struct v4l2_hw_freq_seek s;
    memset(&s, 0, sizeof(s));
    s.tuner = 0;
    s.type = V4L2_TUNER_RADIO;
    s.seek_upward = up;
    s.wrap_around = wrap;
    s.spacing = SPACING_HZ;
    s.rangelow = BAND_LOW_KHZ * FAC_VALUE;
    s.rangehigh = BAND_HIGH_KHZ * FAC_VALUE;
    if (ioctl(sFd, VIDIOC_S_HW_FREQ_SEEK, &s) < 0) {
        ALOGE("VIDIOC_S_HW_FREQ_SEEK: %s", strerror(errno));
        return 0;
    }
    return getFreqKhz();
}

static uint32_t mhzToKhz(jfloat mhz) {
    return (uint32_t)(mhz * 1000.0f + 0.5f);
}

static jboolean openDev(JNIEnv*, jobject) {
    if (sFd >= 0) return JNI_TRUE;
    sFd = open(FM_DEVICE, O_RDWR | O_CLOEXEC);
    if (sFd < 0) {
        ALOGE("open %s: %s", FM_DEVICE, strerror(errno));
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

static jboolean closeDev(JNIEnv*, jobject) {
    if (sFd >= 0) {
        close(sFd);
        sFd = -1;
    }
    return JNI_TRUE;
}

static jboolean tune(JNIEnv*, jobject, jfloat freq) {
    if (sFd < 0) return JNI_FALSE;
    return setFreqKhz(mhzToKhz(freq)) ? JNI_TRUE : JNI_FALSE;
}

static jboolean powerUp(JNIEnv* env, jobject obj, jfloat freq) {
    if (sFd < 0 && !openDev(env, obj)) return JNI_FALSE;
    if (!tune(env, obj, freq)) return JNI_FALSE;
    setCtrl(V4L2_CID_AUDIO_MUTE, 0);
    return JNI_TRUE;
}

static jboolean powerDown(JNIEnv*, jobject, jint) {
    if (sFd < 0) return JNI_TRUE;
    setCtrl(V4L2_CID_AUDIO_MUTE, 1);
    return JNI_TRUE;
}

static jfloat seek(JNIEnv*, jobject, jfloat freq, jboolean isUp) {
    if (sFd < 0) return 0;
    uint32_t khz = mhzToKhz(freq);
    if (getFreqKhz() != khz) setFreqKhz(khz);
    setCtrl(V4L2_CID_AUDIO_MUTE, 1);
    uint32_t found = seekKhz(isUp, true);
    setCtrl(V4L2_CID_AUDIO_MUTE, 0);
    return found ? found / 1000.0f : 0;
}

static jshortArray autoScan(JNIEnv* env, jobject) {
    if (sFd < 0) return nullptr;
    std::vector<jshort> stations;
    sStopScan = false;
    setCtrl(V4L2_CID_AUDIO_MUTE, 1);
    setFreqKhz(BAND_LOW_KHZ);
    uint32_t last = BAND_LOW_KHZ;
    while (!sStopScan) {
        uint32_t khz = seekKhz(true, false);
        if (khz == 0 || khz <= last) break;   /* end of the band or failure */
        stations.push_back((jshort)(khz / 100));
        last = khz;
        if (khz >= BAND_HIGH_KHZ) break;
    }
    setCtrl(V4L2_CID_AUDIO_MUTE, 0);
    jshortArray result = env->NewShortArray(stations.size());
    if (result != nullptr && !stations.empty())
        env->SetShortArrayRegion(result, 0, stations.size(), stations.data());
    return result;
}

static jboolean stopScan(JNIEnv*, jobject) {
    sStopScan = true;
    if (sFd >= 0) setCtrl(V4L2_CID_S610_SEEK_CANCEL, 1);
    return JNI_TRUE;
}

static jint setMute(JNIEnv*, jobject, jboolean mute) {
    if (sFd < 0) return -1;
    return setCtrl(V4L2_CID_AUDIO_MUTE, mute ? 1 : 0) ? 0 : -1;
}

/* No RDS support; the headset cable is the only antenna. */
static jint setRds(JNIEnv*, jobject, jboolean) { return 0; }
static jshort readRds(JNIEnv*, jobject) { return 0; }
static jbyteArray getPs(JNIEnv*, jobject) { return nullptr; }
static jbyteArray getLrText(JNIEnv*, jobject) { return nullptr; }
static jshort activeAf(JNIEnv*, jobject) { return 0; }
static jint isRdsSupport(JNIEnv*, jobject) { return 0; }
static jint switchAntenna(JNIEnv*, jobject, jint) { return 0; }

static const JNINativeMethod gMethods[] = {
    {"openDev", "()Z", (void*)openDev},
    {"closeDev", "()Z", (void*)closeDev},
    {"powerUp", "(F)Z", (void*)powerUp},
    {"powerDown", "(I)Z", (void*)powerDown},
    {"tune", "(F)Z", (void*)tune},
    {"seek", "(FZ)F", (void*)seek},
    {"autoScan", "()[S", (void*)autoScan},
    {"stopScan", "()Z", (void*)stopScan},
    {"setRds", "(Z)I", (void*)setRds},
    {"readRds", "()S", (void*)readRds},
    {"getPs", "()[B", (void*)getPs},
    {"getLrText", "()[B", (void*)getLrText},
    {"activeAf", "()S", (void*)activeAf},
    {"setMute", "(Z)I", (void*)setMute},
    {"isRdsSupport", "()I", (void*)isRdsSupport},
    {"switchAntenna", "(I)I", (void*)switchAntenna},
};

jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_4) != JNI_OK) return -1;
    jclass cls = env->FindClass("com/android/fmradio/FmNative");
    if (cls == nullptr) return -1;
    if (env->RegisterNatives(cls, gMethods, sizeof(gMethods) / sizeof(gMethods[0])) < 0) return -1;
    return JNI_VERSION_1_4;
}
