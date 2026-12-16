/*
 * FM radio JNI (com.android.fmradio.FmNative) for the Samsung S610 FM tuner of the Exynos 7570.
 *
 * The S610 driver is a V4L2 radio device (/dev/radio0): opening it powers the tuner up, closing it
 * powers it down. Frequencies go through VIDIOC_S/G_FREQUENCY in units of kHz * 16000 (FAC_VALUE in
 * radio-s610.c), seeks through VIDIOC_S_HW_FREQ_SEEK (spacing in Hz). The demodulated audio reaches
 * the AUDMIXER and is captured by the audio HAL (AUDIO_DEVICE_IN_FM_TUNER), so this library only
 * drives the tuner. The app works in MHz (float) and "stations" of MHz * 10 (short).
 * RDS: a decoder for the programme service name and radio text is in (see readRds()), but
 * disabled: the tuner interrupt that delivers the blocks does not fire on this port.
 */

#define LOG_TAG "FmS610"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <atomic>
#include <mutex>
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
#define V4L2_CID_S610_RDS_ON (V4L2_CID_S610_BASE + 0x0A)
#define TUNER_VOLUME_MAX 15                /* V4L2_CID_AUDIO_VOLUME range 0..15 */
#define RDS_READ_SIZE 48                   /* RDS_MEM_MAX_THRESH of the driver: 16 blocks */

static int sFd = -1;
static void rdsReset();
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

/* Mute or unmute the tuner audio. The S610 driver inverts the V4L2 mute
 * control (FM_MUTE_ON = 0, FM_MUTE_OFF = 1), and its cached default (1, off)
 * does not match the hardware, which powers up muted: an unmute is therefore
 * written as mute + unmute, so that the driver always applies it. */
static bool tunerMute(bool mute) {
    if (mute) return setCtrl(V4L2_CID_AUDIO_MUTE, 0);
    setCtrl(V4L2_CID_AUDIO_MUTE, 0);
    return setCtrl(V4L2_CID_AUDIO_MUTE, 1);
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
    rdsReset();
    return setFreqKhz(mhzToKhz(freq)) ? JNI_TRUE : JNI_FALSE;
}

static jboolean powerUp(JNIEnv* env, jobject obj, jfloat freq) {
    if (sFd < 0 && !openDev(env, obj)) return JNI_FALSE;
    if (!tune(env, obj, freq)) return JNI_FALSE;
    /* Full tuner output level: the driver's volume control defaults to 1 of 15, which is -42 dB
     * (vol_level_init[] in radio-s610.c). The app's volume is the media stream volume. Written as
     * 14 then 15, so that a cached 15 from an earlier power-up is applied again. */
    setCtrl(V4L2_CID_AUDIO_VOLUME, TUNER_VOLUME_MAX - 1);
    setCtrl(V4L2_CID_AUDIO_VOLUME, TUNER_VOLUME_MAX);
    tunerMute(false);
    return JNI_TRUE;
}

static jboolean powerDown(JNIEnv*, jobject, jint) {
    if (sFd < 0) return JNI_TRUE;
    tunerMute(true);
    return JNI_TRUE;
}

static jfloat seek(JNIEnv*, jobject, jfloat freq, jboolean isUp) {
    if (sFd < 0) return 0;
    rdsReset();
    uint32_t khz = mhzToKhz(freq);
    if (getFreqKhz() != khz) setFreqKhz(khz);
    tunerMute(true);
    uint32_t found = seekKhz(isUp, true);
    tunerMute(false);
    return found ? found / 1000.0f : 0;
}

static jshortArray autoScan(JNIEnv* env, jobject) {
    if (sFd < 0) return nullptr;
    std::vector<jshort> stations;
    sStopScan = false;
    tunerMute(true);
    setFreqKhz(BAND_LOW_KHZ);
    uint32_t last = BAND_LOW_KHZ;
    while (!sStopScan) {
        uint32_t khz = seekKhz(true, false);
        if (khz == 0 || khz <= last) break;   /* end of the band or failure */
        stations.push_back((jshort)(khz / 100));
        last = khz;
        if (khz >= BAND_HIGH_KHZ) break;
    }
    tunerMute(false);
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
    return tunerMute(mute) ? 0 : -1;
}

/*
 * RDS. With V4L2_CID_S610_RDS_ON = 1 (raw mode, no in-kernel parser) read() returns RDS blocks of
 * 3 bytes: data LSB, data MSB, status (bits 0-2 block type A/B/C/C'/D, bits 3-4 corrected errors,
 * 3 = uncorrectable). The driver wakes readers once 16 blocks are queued, so readRds(), which the
 * app polls every 500 ms, only reads when poll() says data is there. Decoded here: the programme
 * service name (groups 0A/0B) and the radio text (groups 2A/2B).
 */
static std::mutex sRdsLock;
static uint16_t sBlk[5];                /* the last blocks A..D of the current group */
static uint8_t sBlkSeen;                /* bit n: block n received for the current group */
static char sPs[9], sPsNew[9];
static uint8_t sPsSegs;
static char sRt[65], sRtNew[65];
static uint32_t sRtSegs;
static int sRtAb = -1;
static int sRtLen = 64;
static int sEvents;

static void rdsReset() {
    std::lock_guard<std::mutex> l(sRdsLock);
    memset(sPs, 0, sizeof(sPs));
    memset(sPsNew, ' ', 8);
    sPsSegs = 0;
    memset(sRt, 0, sizeof(sRt));
    memset(sRtNew, ' ', 64);
    sRtSegs = 0;
    sRtAb = -1;
    sRtLen = 64;
    sBlkSeen = 0;
    sEvents = 0;
}

static char rdsChar(uint8_t c) {
    return (c >= 0x20 && c < 0x7f) ? (char)c : ' ';
}

static void rdsGroup() {
    uint16_t b = sBlk[1];
    int type = b >> 12;
    bool versionB = b & 0x0800;

    if (type == 0 && (sBlkSeen & (1 << 3))) {
        int seg = b & 0x3;
        sPsNew[seg * 2] = rdsChar(sBlk[3] >> 8);
        sPsNew[seg * 2 + 1] = rdsChar(sBlk[3] & 0xff);
        sPsSegs |= 1 << seg;
        if (sPsSegs == 0xf) {
            sPsNew[8] = 0;
            if (strcmp(sPs, sPsNew) != 0) {
                memcpy(sPs, sPsNew, sizeof(sPs));
                sEvents |= 0x0008;        /* RDS_EVENT_PROGRAMNAME */
            }
            sPsSegs = 0;
        }
    } else if (type == 2) {
        int ab = (b >> 4) & 1;
        int seg = b & 0xf;
        int n = versionB ? 2 : 4;
        if (ab != sRtAb) {            /* text A/B flag toggled: a new text */
            memset(sRtNew, ' ', 64);
            sRtSegs = 0;
            sRtLen = 64;
            sRtAb = ab;
        }
        char c[4];
        int have = 0;
        if (!versionB && (sBlkSeen & (1 << 2))) {
            c[0] = sBlk[2] >> 8;
            c[1] = sBlk[2] & 0xff;
            have = 2;
        }
        if (sBlkSeen & (1 << 3)) {
            c[have] = sBlk[3] >> 8;
            c[have + 1] = sBlk[3] & 0xff;
            have += 2;
        }
        if (have != n) return;
        for (int i = 0; i < n; i++) {
            int pos = seg * n + i;
            if (pos >= sRtLen) break;
            if (c[i] == 0x0d) {           /* end of the text */
                sRtLen = pos;
                break;
            }
            sRtNew[pos] = rdsChar(c[i]);
        }
        sRtSegs |= 1u << seg;
        int segs = (sRtLen + n - 1) / n;
        uint32_t all = segs >= 32 ? 0xffffffffu : (1u << segs) - 1;
        if ((sRtSegs & all) == all) {
            char text[65];
            memcpy(text, sRtNew, sRtLen);
            text[sRtLen] = 0;
            for (int i = sRtLen - 1; i >= 0 && text[i] == ' '; i--) text[i] = 0;
            if (text[0] && strcmp(sRt, text) != 0) {
                memcpy(sRt, text, sizeof(sRt));
                sEvents |= 0x0040;        /* RDS_EVENT_LAST_RADIOTEXT */
            }
            sRtSegs = 0;
        }
    }
}

static void rdsBlock(uint16_t data, uint8_t status) {
    int type = status & 0x7;
    int errors = (status >> 3) & 0x3;
    if (type == 3) type = 2;              /* C' */
    if (type > 4 || errors == 3) {
        if (type == 1) sBlkSeen = 0;      /* a bad block B loses the group */
        return;
    }
    if (type == 0) {                      /* a new group starts */
        sBlkSeen = 1;
        sBlk[0] = data;
        return;
    }
    if (type == 1) sBlkSeen &= 1;
    sBlk[type] = data;
    sBlkSeen |= 1 << type;
    if (type == 4 && (sBlkSeen & (1 << 1))) {
        rdsGroup();
        sBlkSeen = 0;
    }
}

static jint setRds(JNIEnv*, jobject, jboolean on) {
    if (sFd < 0) return -1;
    rdsReset();
    bool ok = setCtrl(V4L2_CID_S610_RDS_ON, on ? 1 : 0);
    ALOGD("RDS %s: %s", on ? "on" : "off", ok ? "ok" : "failed");
    return ok ? 0 : -1;
}

static jshort readRds(JNIEnv*, jobject) {
    if (sFd < 0) return 0;
    struct pollfd p = {.fd = sFd, .events = POLLIN};
    if (poll(&p, 1, 0) > 0 && (p.revents & POLLIN)) {
        uint8_t buf[RDS_READ_SIZE];
        ssize_t n = read(sFd, buf, sizeof(buf));
        ALOGV("RDS read %zd bytes", n);
        std::lock_guard<std::mutex> l(sRdsLock);
        for (ssize_t i = 0; i + 2 < n; i += 3)
            rdsBlock(buf[i] | (buf[i + 1] << 8), buf[i + 2]);
    }
    std::lock_guard<std::mutex> l(sRdsLock);
    jshort events = sEvents;
    sEvents = 0;
    return events;
}

static jbyteArray toBytes(JNIEnv* env, const char* s) {
    size_t len = strlen(s);
    jbyteArray a = env->NewByteArray(len);
    if (a != nullptr) env->SetByteArrayRegion(a, 0, len, (const jbyte*)s);
    return a;
}

static jbyteArray getPs(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> l(sRdsLock);
    return sPs[0] ? toBytes(env, sPs) : nullptr;
}

static jbyteArray getLrText(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> l(sRdsLock);
    return sRt[0] ? toBytes(env, sRt) : nullptr;
}

/* No alternative frequencies; the headset cable is the only antenna. */
static jshort activeAf(JNIEnv*, jobject) { return 0; }
/* Off for now: the driver only delivers RDS blocks from the tuner interrupt (INT_RDS_BYTES), which
 * never fires on this port (GIC 227 stays at 0), and enabling RDS takes a kernel wakelock. The
 * decoder above is ready for when it does. */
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
