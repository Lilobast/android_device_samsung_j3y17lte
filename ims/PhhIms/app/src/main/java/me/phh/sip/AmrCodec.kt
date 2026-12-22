//SPDX-License-Identifier: GPL-2.0
package me.phh.sip

/** The two voice codecs of IMS calls, in the bandwidth-efficient packing of RFC 4867. */
class AmrCodec private constructor(
    val name: String,
    val mime: String,
    val sampleRate: Int,
    val bandwidth: Int,
    // speech bits and bit rate of each mode
    val bits: IntArray,
    val rates: IntArray,
    // comfort noise comes as the frame type after the modes
    private val noiseBits: Int,
    // when the other side does not restrict it
    val defaultMode: Int
) {
    companion object {
        val NARROWBAND = AmrCodec("AMR", "audio/3gpp", 8000, 38,
            intArrayOf(95, 103, 118, 134, 148, 159, 204, 244),
            intArrayOf(4750, 5150, 5900, 6700, 7400, 7950, 10200, 12200), 39, 7)
        // 12.65 kbps is what all networks do
        val WIDEBAND = AmrCodec("AMR-WB", "audio/amr-wb", 16000, 41,
            intArrayOf(132, 177, 253, 285, 317, 365, 397, 461, 477),
            intArrayOf(6600, 8850, 12650, 14250, 15850, 18250, 19850, 23050, 23850), 40, 2)
    }

    /** 20 ms */
    val frameSamples = sampleRate / 50

    /** One encoder frame (a header byte, then the speech bits) as RTP payload. */
    fun pack(data: ByteArray, pos: Int, mode: Int, modeRequest: Int): ByteArray {
        // 10 bits: requested mode, no more frames, mode, good quality
        val out = ByteArray((10 + bits[mode] + 7) / 8)
        out[0] = ((modeRequest shl 4) or (mode shr 1)).toByte()
        out[1] = (((mode and 1) shl 7) or 0x40).toByte()
        for (i in 0 until (bits[mode] + 7) / 8) {
            val b = data[pos + 1 + i].toInt() and 0xff
            out[1 + i] = (out[1 + i].toInt() or (b shr 2)).toByte()
            if (2 + i < out.size) out[2 + i] = ((b and 3) shl 6).toByte()
        }
        return out
    }

    /** The first frame of an RTP payload as the decoder wants it, or null without usable voice. */
    fun unpack(packet: ByteArray, start: Int, end: Int): ByteArray? {
        if (end - start < 2) return null
        val type = ((packet[start].toInt() and 7) shl 1) or ((packet[start + 1].toInt() and 0x80) shr 7)
        val count = if (type < bits.size) bits[type] else if (type == bits.size) noiseBits else return null
        if (end - start < (10 + count + 7) / 8) return null
        val out = ByteArray(1 + (count + 7) / 8)
        out[0] = ((type shl 3) or 4).toByte()
        for (i in 1 until out.size) {
            // 6 bits of this byte, 2 bits of the next one
            val left = (packet[start + i].toInt() and 0x3f) shl 2
            val right = if (start + i + 1 < end) (packet[start + i + 1].toInt() and 0xff) shr 6 else 0
            out[i] = (left or right).toByte()
        }
        return out
    }
}
