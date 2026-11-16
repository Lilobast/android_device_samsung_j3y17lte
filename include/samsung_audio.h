/*
 * Copyright (C) 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 *
 * hardware/samsung/audio for the J3 2017 (Exynos 7570 + COD9002X, card "Smdk7570-audio").
 * PCM devices as declared by the stock mixer_paths.xml (<pcmdai .../>) and the machine driver
 * (sound/soc/samsung/smdk7570-cod9002.c):
 *   0 i2s0-pri (capture)   2 voice call (CP)   3 bluetooth SCO   4 FM
 *   7 eax0 (playback)      8 eax1 (low-latency) 9 eax2 (deep buffer)
 * The speaker is an external DAC/amp on I2S1, driven by the kernel: no TFA/amp handling needed.
 */

#ifndef SAMSUNG_AUDIO_H
#define SAMSUNG_AUDIO_H

#include <telephony/ril.h>

#define MIXER_CARD 0
#define SOUND_CARD 0

/* Playback */
#define SOUND_DEEP_BUFFER_DEVICE 9
#define SOUND_PLAYBACK_DEVICE 7
#define SOUND_PLAYBACK_SCO_DEVICE 3

/* Capture */
#define SOUND_CAPTURE_DEVICE 0
#define SOUND_CAPTURE_SCO_DEVICE 3

/* Voice calls: the CP link; the modem itself does the call audio, the HAL only opens the link */
#define SOUND_PLAYBACK_VOICE_DEVICE 2
#define SOUND_CAPTURE_VOICE_DEVICE 2

#ifndef RIL_UNSOL_SNDMGR_WB_AMR_REPORT
#ifdef RIL_UNSOL_WB_AMR_STATE
#define RIL_UNSOL_SNDMGR_WB_AMR_REPORT RIL_UNSOL_WB_AMR_STATE
#else
#define RIL_UNSOL_SNDMGR_WB_AMR_REPORT 0
#endif
#endif

/* Unused */
#define SOUND_CAPTURE_LOOPBACK_AEC_DEVICE 0
#define SOUND_CAPTURE_HOTWORD_DEVICE 0

#define SWAP_SPEAKER_ON_SCREEN_ROTATION 0
#define SUPPORTS_IRQ_AFFINITY 0

#endif  // SAMSUNG_AUDIO_H
