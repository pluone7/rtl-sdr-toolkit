package com.pluone7.rtlsdrtoolkit.dsp

/**
 * HDLC deframer (flag 0x7E, bit unstuffing, CRC-16/X25) shared by AX.25 (APRS) and AIS.
 * Feed bits in transmission order. [onFrame] gets the packed bytes (LSB first, as on the wire) and the bit count
 * without the CRC; the same bit stream is what AIS message fields are read from.
 */
class HdlcDecoder(private val onFrame: (bytes: ByteArray, dataBits: Int) -> Unit) {
    private val buf = ByteArray(1100)
    private var nbits = 0
    private var ones = 0
    private var shift = 0

    fun bit(b: Int) {
        shift = ((shift ushr 1) or (b shl 7)) and 0xFF
        if (shift == 0x7E) {
            val total = nbits - 7
            if (total >= 17 * 8 && total % 8 == 0 && total / 8 <= buf.size) {
                val bytes = buf.copyOf(total / 8)
                if (crcResidue(bytes) == 0xF0B8) onFrame(bytes, total - 16)
            }
            nbits = 0; ones = 0
            return
        }
        if (b == 1) {
            ones++
            if (ones >= 7) { nbits = 0; ones = 0; return }
            append(1)
        } else {
            if (ones == 5) { ones = 0; return } // stuffed zero
            ones = 0
            append(0)
        }
    }

    private fun append(b: Int) {
        if (nbits >= buf.size * 8) { nbits = 0; return }
        val i = nbits shr 3
        if ((nbits and 7) == 0) buf[i] = 0
        if (b == 1) buf[i] = (buf[i].toInt() or (1 shl (nbits and 7))).toByte()
        nbits++
    }

    companion object {
        fun crcResidue(d: ByteArray): Int {
            var crc = 0xFFFF
            for (x in d) {
                crc = crc xor (x.toInt() and 0xFF)
                for (k in 0 until 8) crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8408 else crc ushr 1
            }
            return crc
        }
    }
}

/** Slices a soft signal into bits with a simple transition-locked clock, then NRZI-decodes into an HDLC deframer. */
class BitSlicer(private val samplesPerBit: Double, private val hdlc: HdlcDecoder, private val adaptive: Boolean) {
    private var c = 0.0
    private var lastSym = 0
    private var prevLevel = 1
    private var mean = 0.0

    /** [x] is the soft value; sign (relative to [adaptive] mean) is the symbol. */
    fun push(x: Float) {
        if (adaptive) mean += 0.005 * (x - mean)
        val sym = if (x - mean > 0) 1 else 0
        c += 1.0
        if (sym != lastSym) { lastSym = sym; c += (samplesPerBit / 2 - c) * 0.3 }
        if (c >= samplesPerBit) {
            c -= samplesPerBit
            hdlc.bit(if (sym == prevLevel) 1 else 0) // NRZI: no change = 1
            prevLevel = sym
        }
    }
}

/** Bell-202 AFSK (1200/2200 Hz) soft demodulator at 48 kHz: positive = mark. */
class Afsk1200 {
    private val n = 40
    private val tc = DoubleArray(240) { Math.cos(2 * Math.PI * 1200.0 * it / 48000) }
    private val ts = DoubleArray(240) { Math.sin(2 * Math.PI * 1200.0 * it / 48000) }
    private val uc = DoubleArray(240) { Math.cos(2 * Math.PI * 2200.0 * it / 48000) }
    private val us = DoubleArray(240) { Math.sin(2 * Math.PI * 2200.0 * it / 48000) }
    private val r = Array(4) { DoubleArray(n) }
    private val sum = DoubleArray(4)
    private var idx = 0
    private var ph = 0

    fun demod(x: Float): Float {
        val v = doubleArrayOf(x * tc[ph], x * ts[ph], x * uc[ph], x * us[ph])
        for (k in 0 until 4) { sum[k] += v[k] - r[k][idx]; r[k][idx] = v[k] }
        idx = (idx + 1) % n; ph = (ph + 1) % 240
        val m = sum[0] * sum[0] + sum[1] * sum[1]
        val s = sum[2] * sum[2] + sum[3] * sum[3]
        return ((m - s) / (m + s + 1e-9)).toFloat()
    }
}

/**
 * Bit slicer for an integer number of samples per bit: tracks the sampling phase with the widest eye
 * (largest smoothed magnitude), then decides each bit from a 3-sample average. More robust in noise than
 * transition-locked clocks. With [nrzi] the output is NRZI-decoded (no change = 1), otherwise raw levels.
 */
class PhaseSlicer(private val spb: Int, private val nrzi: Boolean, private val emit: (Int) -> Unit) {
    private val buf = FloatArray(spb)
    private val eye = FloatArray(spb)
    private var k = 0
    private var mean = 0f
    private var prev = 1

    fun push(x: Float) {
        mean += 0.002f * (x - mean)
        buf[k++] = x - mean
        if (k < spb) return
        k = 0
        var best = 0; var bestE = -1f
        var bestSm = 0f
        for (i in 0 until spb) {
            val sm = (buf[(i + spb - 1) % spb] + buf[i] + buf[(i + 1) % spb]) / 3f
            eye[i] = 0.98f * eye[i] + 0.02f * Math.abs(sm)
            if (eye[i] > bestE) { bestE = eye[i]; best = i; bestSm = sm }
        }
        val sym = if (bestSm > 0) 1 else 0
        if (nrzi) { emit(if (sym == prev) 1 else 0); prev = sym } else emit(sym)
    }
}
