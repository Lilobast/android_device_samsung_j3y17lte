/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 *
 * Galaxy J3 2017 sensors sub-HAL (HIDL 2.1, loaded by the AIDL multihal): the stock Samsung kernel drivers
 * (drivers/sensors, ported from 3.18) expose each sensor as an input device with sysfs controls:
 *   accelerometer_sensor  K2HH, EV_REL REL_X/Y/Z, +-4 g, 0.122 mg/LSB; /sys/class/input/inputN/{enable,poll_delay}
 *   proximity_sensor      GP2AP070S or STK3013, EV_ABS ABS_DISTANCE 0 = near, 1 = far; .../inputN/enable
 * Calibration stays whatever the kernel read from /efs (read-only); this HAL never writes calibration.
 */

#define LOG_TAG "sensors.j3"

#include <android/hardware/sensors/2.1/types.h>
#include <dirent.h>
#include <fcntl.h>
#include <linux/input.h>
#include <log/log.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <utils/SystemClock.h>

#include <atomic>
#include <map>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#include "V2_1/SubHal.h"

namespace android {
namespace hardware {
namespace sensors {
namespace V2_1 {
namespace subhal {
namespace implementation {

using ::android::hardware::hidl_handle;
using ::android::hardware::hidl_string;
using ::android::hardware::hidl_vec;
using ::android::hardware::Return;
using ::android::hardware::Void;
using ::android::hardware::sensors::V1_0::MetaDataEventType;
using ::android::hardware::sensors::V1_0::OperationMode;
using ::android::hardware::sensors::V1_0::RateLevel;
using ::android::hardware::sensors::V1_0::Result;
using ::android::hardware::sensors::V1_0::SensorFlagBits;
using ::android::hardware::sensors::V1_0::SensorStatus;
using ::android::hardware::sensors::V1_0::SharedMemInfo;
using ::android::hardware::sensors::V2_1::Event;
using ::android::hardware::sensors::V2_1::ISensors;
using ::android::hardware::sensors::V2_1::SensorInfo;
using ::android::hardware::sensors::V2_1::SensorType;
using ::android::hardware::sensors::V2_1::implementation::IHalProxyCallback;
using ::android::hardware::sensors::V2_1::implementation::ISensorsSubHal;
using ScopedWakelock = ::android::hardware::sensors::V2_1::implementation::IHalProxyCallback::ScopedWakelock;

namespace {

constexpr float kGravity = 9.80665f;
constexpr float kAccelScale = kGravity * 0.122e-3f;  // m/s^2 per LSB at +-4 g
constexpr float kProxFar = 5.0f;                     // cm

bool writeSysfs(const std::string& path, const std::string& value) {
    int fd = open(path.c_str(), O_WRONLY | O_CLOEXEC);
    if (fd < 0) {
        ALOGE("open %s: %s", path.c_str(), strerror(errno));
        return false;
    }
    bool ok = write(fd, value.c_str(), value.size()) == static_cast<ssize_t>(value.size());
    if (!ok) ALOGE("write %s=%s: %s", path.c_str(), value.c_str(), strerror(errno));
    close(fd);
    return ok;
}

// Finds /sys/class/input/inputN and /dev/input/eventM of the input device with this name.
bool findInput(const std::string& name, std::string* sysDir, std::string* devNode) {
    DIR* dir = opendir("/sys/class/input");
    if (!dir) return false;
    bool found = false;
    while (dirent* de = readdir(dir)) {
        if (strncmp(de->d_name, "input", 5) != 0) continue;
        std::string base = std::string("/sys/class/input/") + de->d_name;
        char buf[64] = {};
        int fd = open((base + "/name").c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) continue;
        ssize_t n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n <= 0) continue;
        if (buf[n - 1] == '\n') buf[n - 1] = 0;
        if (name != buf) continue;
        DIR* sub = opendir(base.c_str());
        if (!sub) continue;
        while (dirent* se = readdir(sub)) {
            if (strncmp(se->d_name, "event", 5) == 0) {
                *sysDir = base;
                *devNode = std::string("/dev/input/") + se->d_name;
                found = true;
                break;
            }
        }
        closedir(sub);
        if (found) break;
    }
    closedir(dir);
    return found;
}

}  // namespace

class SensorsSubHal;

class InputSensor {
  public:
    enum class Kind { Accel, Prox };

    InputSensor(SensorsSubHal* hal, const SensorInfo& info, Kind kind, const std::string& input)
        : mHal(hal), mInfo(info), mKind(kind) {
        if (!findInput(input, &mSysDir, &mDevNode)) {
            ALOGE("input device %s not found", input.c_str());
            return;
        }
        mFd = open(mDevNode.c_str(), O_RDONLY | O_CLOEXEC | O_NONBLOCK);
        if (mFd < 0 || pipe2(mWake, O_CLOEXEC | O_NONBLOCK) < 0) {
            ALOGE("open %s: %s", mDevNode.c_str(), strerror(errno));
            return;
        }
        mValid = true;
        mThread = std::thread([this] { run(); });
        ALOGI("%s: %s (%s)", mInfo.name.c_str(), mSysDir.c_str(), mDevNode.c_str());
    }

    ~InputSensor() {
        if (mThread.joinable()) {
            mStop = true;
            char c = 0;
            (void)!write(mWake[1], &c, 1);
            mThread.join();
        }
        if (mFd >= 0) close(mFd);
    }

    bool valid() const { return mValid; }
    const SensorInfo& info() const { return mInfo; }
    bool isWakeUp() const { return mInfo.flags & static_cast<uint32_t>(SensorFlagBits::WAKE_UP); }

    void activate(bool enable);
    void batch(int64_t samplingPeriodNs);
    Result flush();

  private:
    void run();
    void post(std::vector<Event> events);
    Event makeEvent() const {
        Event ev{};
        ev.sensorHandle = mInfo.sensorHandle;
        ev.sensorType = mInfo.type;
        ev.timestamp = ::android::elapsedRealtimeNano();
        return ev;
    }
    Event proxEvent(int value) const {
        Event ev = makeEvent();
        ev.u.scalar = value ? kProxFar : 0.0f;
        return ev;
    }

    SensorsSubHal* mHal;
    SensorInfo mInfo;
    Kind mKind;
    std::string mSysDir, mDevNode;
    int mFd = -1;
    int mWake[2] = {-1, -1};
    bool mValid = false;
    std::atomic_bool mEnabled{false}, mStop{false};
    int64_t mPeriodNs = 200000000;
    int mRel[3] = {0, 0, 0};
    std::mutex mLock;
    std::thread mThread;
};

class SensorsSubHal : public ISensorsSubHal {
  public:
    SensorsSubHal() {
        SensorInfo accel{};
        accel.sensorHandle = 1;
        accel.name = "K2HH Accelerometer";
        accel.vendor = "STMicroelectronics";
        accel.version = 1;
        accel.type = SensorType::ACCELEROMETER;
        accel.typeAsString = "android.sensor.accelerometer";
        accel.maxRange = 4 * kGravity;
        accel.resolution = kAccelScale;
        accel.power = 0.25f;
        accel.minDelay = 10000;    // us (100 Hz)
        accel.maxDelay = 1000000;  // us
        accel.flags = 0;           // continuous
        add(accel, InputSensor::Kind::Accel, "accelerometer_sensor");

        SensorInfo prox{};
        prox.sensorHandle = 2;
        prox.name = "Proximity Sensor";
        prox.vendor = "Sharp/Sensortek";
        prox.version = 1;
        prox.type = SensorType::PROXIMITY;
        prox.typeAsString = "android.sensor.proximity";
        prox.maxRange = kProxFar;
        prox.resolution = kProxFar;
        prox.power = 0.75f;
        prox.minDelay = 0;
        prox.maxDelay = 0;
        prox.flags = static_cast<uint32_t>(SensorFlagBits::WAKE_UP) |
                     static_cast<uint32_t>(SensorFlagBits::ON_CHANGE_MODE);
        add(prox, InputSensor::Kind::Prox, "proximity_sensor");
    }

    Return<void> getSensorsList_2_1(ISensors::getSensorsList_2_1_cb cb) override {
        std::vector<SensorInfo> list;
        for (auto& s : mSensors) list.push_back(s.second->info());
        cb(list);
        return Void();
    }
    Return<Result> setOperationMode(OperationMode mode) override {
        return mode == OperationMode::NORMAL ? Result::OK : Result::BAD_VALUE;
    }
    Return<Result> activate(int32_t handle, bool enabled) override {
        auto s = mSensors.find(handle);
        if (s == mSensors.end()) return Result::BAD_VALUE;
        s->second->activate(enabled);
        return Result::OK;
    }
    Return<Result> batch(int32_t handle, int64_t samplingPeriodNs, int64_t) override {
        auto s = mSensors.find(handle);
        if (s == mSensors.end()) return Result::BAD_VALUE;
        s->second->batch(samplingPeriodNs);
        return Result::OK;
    }
    Return<Result> flush(int32_t handle) override {
        auto s = mSensors.find(handle);
        return s == mSensors.end() ? Result::BAD_VALUE : s->second->flush();
    }
    Return<Result> injectSensorData_2_1(const Event&) override { return Result::INVALID_OPERATION; }
    Return<void> registerDirectChannel(const SharedMemInfo&,
                                       ISensors::registerDirectChannel_cb cb) override {
        cb(Result::INVALID_OPERATION, -1);
        return Void();
    }
    Return<Result> unregisterDirectChannel(int32_t) override { return Result::INVALID_OPERATION; }
    Return<void> configDirectReport(int32_t, int32_t, RateLevel,
                                    ISensors::configDirectReport_cb cb) override {
        cb(Result::INVALID_OPERATION, 0);
        return Void();
    }
    Return<void> debug(const hidl_handle& fd, const hidl_vec<hidl_string>&) override {
        if (fd.getNativeHandle() == nullptr || fd->numFds < 1) return Void();
        std::ostringstream out;
        for (auto& s : mSensors) out << s.second->info().name << "\n";
        (void)!write(fd->data[0], out.str().c_str(), out.str().size());
        return Void();
    }
    const std::string getName() override { return "J3SensorsSubHal"; }
    Return<Result> initialize(const sp<IHalProxyCallback>& cb) override {
        mCallback = cb;
        return Result::OK;
    }

    void postEvents(const std::vector<Event>& events, bool wakeup) {
        if (mCallback == nullptr) return;
        ScopedWakelock wakelock = mCallback->createScopedWakelock(wakeup);
        mCallback->postEvents(events, std::move(wakelock));
    }

  private:
    void add(const SensorInfo& info, InputSensor::Kind kind, const char* input) {
        auto s = std::make_shared<InputSensor>(this, info, kind, input);
        if (s->valid()) mSensors[info.sensorHandle] = s;
    }

    std::map<int32_t, std::shared_ptr<InputSensor>> mSensors;
    sp<IHalProxyCallback> mCallback;
};

void InputSensor::post(std::vector<Event> events) {
    mHal->postEvents(events, isWakeUp());
}

void InputSensor::activate(bool enable) {
    std::lock_guard<std::mutex> lock(mLock);
    if (enable && mKind == Kind::Accel) {
        writeSysfs(mSysDir + "/poll_delay", std::to_string(mPeriodNs));
    }
    writeSysfs(mSysDir + "/enable", enable ? "1" : "0");
    mEnabled = enable;
    if (enable && mKind == Kind::Prox) {
        // on-change sensor: report the current state right away
        input_absinfo abs{};
        int value = 1;
        if (ioctl(mFd, EVIOCGABS(ABS_DISTANCE), &abs) == 0) value = abs.value;
        post({proxEvent(value)});
    }
}

void InputSensor::batch(int64_t samplingPeriodNs) {
    std::lock_guard<std::mutex> lock(mLock);
    int64_t minNs = static_cast<int64_t>(mInfo.minDelay) * 1000;
    int64_t maxNs = static_cast<int64_t>(mInfo.maxDelay) * 1000;
    if (mKind != Kind::Accel) return;
    mPeriodNs = std::clamp(samplingPeriodNs, minNs, maxNs);
    if (mEnabled) writeSysfs(mSysDir + "/poll_delay", std::to_string(mPeriodNs));
}

Result InputSensor::flush() {
    if (!mEnabled) return Result::BAD_VALUE;
    Event ev{};
    ev.sensorHandle = mInfo.sensorHandle;
    ev.sensorType = SensorType::META_DATA;
    ev.u.meta.what = MetaDataEventType::META_DATA_FLUSH_COMPLETE;
    post({ev});
    return Result::OK;
}

void InputSensor::run() {
    pollfd fds[2] = {{mFd, POLLIN, 0}, {mWake[0], POLLIN, 0}};
    int pendingAbs = -1;
    input_event buf[32];
    while (!mStop) {
        if (poll(fds, 2, -1) < 0) {
            if (errno == EINTR) continue;
            ALOGE("poll: %s", strerror(errno));
            return;
        }
        if (fds[1].revents) break;
        ssize_t n = read(mFd, buf, sizeof(buf));
        if (n <= 0) continue;
        std::vector<Event> out;
        for (size_t i = 0; i < n / sizeof(input_event); i++) {
            const input_event& e = buf[i];
            if (e.type == EV_REL && e.code <= REL_Z) {
                // the input core drops REL events of value 0: an axis keeps its last value then
                mRel[e.code] = e.value;
            } else if (e.type == EV_ABS && e.code == ABS_DISTANCE) {
                pendingAbs = e.value;
            } else if (e.type == EV_SYN && e.code == SYN_REPORT && mEnabled) {
                if (mKind == Kind::Accel) {
                    Event ev = makeEvent();
                    ev.u.vec3.x = mRel[0] * kAccelScale;
                    ev.u.vec3.y = mRel[1] * kAccelScale;
                    ev.u.vec3.z = mRel[2] * kAccelScale;
                    ev.u.vec3.status = SensorStatus::ACCURACY_HIGH;
                    out.push_back(ev);
                } else if (pendingAbs >= 0) {
                    out.push_back(proxEvent(pendingAbs));
                    pendingAbs = -1;
                }
            }
        }
        if (!out.empty()) post(out);
    }
}

}  // namespace implementation
}  // namespace subhal
}  // namespace V2_1
}  // namespace sensors
}  // namespace hardware
}  // namespace android

using ::android::hardware::sensors::V2_1::implementation::ISensorsSubHal;
using ::android::hardware::sensors::V2_1::subhal::implementation::SensorsSubHal;

ISensorsSubHal* sensorsHalGetSubHal_2_1(uint32_t* version) {
    static SensorsSubHal subHal;
    *version = SUB_HAL_2_1_VERSION;
    return &subHal;
}
