LOCAL_PATH := $(call my-dir)

ifeq ($(TARGET_DEVICE),j3y17lte)
include $(call all-makefiles-under,$(LOCAL_PATH))
endif
