LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_SRC_FILES := ssl_stubs.c hwbinder_stubs.cpp supplicant_stubs.cpp
LOCAL_SHARED_LIBRARIES := libhidlbase libutils
LOCAL_MODULE := libshim_wpa
LOCAL_MODULE_TAGS := optional
LOCAL_VENDOR_MODULE := true
include $(BUILD_SHARED_LIBRARY)
