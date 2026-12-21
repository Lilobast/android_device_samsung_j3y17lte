//SPDX-License-Identifier: GPL-2.0
package me.phh.ims

/* The rnnoise native library is not built on Android 11: pass the microphone samples through. */
class Rnnoise {
    fun getFrameSize(): Int = 320
    fun processFrame(input: ByteArray, out: ByteArray) {
        input.copyInto(out)
    }
}
