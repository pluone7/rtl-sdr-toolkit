package com.pluone7.rtlsdrtoolkit.dsp

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class SondeFix(
    val serial: String, val frame: Int, val lat: Double, val lon: Double, val altM: Double,
    val speedMs: Double, val sats: Int, val time: Long,
)

/**
 * Vaisala RS41 radiosonde decoder (4800 baud GFSK, 400-406 MHz) built from the published community frame description:
 * 64-bit header, byte-wise LSB-first bits, XOR scrambling with a 64-byte mask, then CRC-16 protected blocks.
 * Reed-Solomon (24 parity bytes, two interleaved codewords) repairs damaged frames. The exact code parameters are not
 * confirmed from a reference frame, so the decoder self-calibrates: it only starts correcting after it has seen an
 * error-free frame whose syndromes vanish under one of the candidate parameter sets.
 */
class Rs41Decoder(private val onFix: (SondeFix) -> Unit) {
    var frames = 0; private set
    var syncs = 0; private set
    var rsFixed = 0; private set
    var rsCalibrated = false; private set
    private var rsVar = -1
    private val variants = listOf(0, 1, 112).flatMap { f -> listOf(false, true).map { r -> f to r } }
    private var serial = ""
    private var frameNo = 0

    private var w = 0L
    private var collecting = false
    private val frame = ByteArray(520)
    private var nbits = 0
    private var want = 320

    // 48 kHz / 4800 baud = 10 samples per bit
    private val slicer = PhaseSlicer(10, false) { bit(it) }

    fun push(x: Float) = slicer.push(x)

    private fun bit(b: Int) {
        if (!collecting) {
            w = (w ushr 1) or (b.toLong() shl 63)
            if (java.lang.Long.bitCount(w xor HEADER) <= 3) {
                syncs++
                collecting = true; nbits = 64; want = 320
                for (i in 0 until 8) frame[i] = HEADER_BYTES[i]
            }
            return
        }
        val i = nbits shr 3
        if ((nbits and 7) == 0) frame[i] = 0
        if (b == 1) frame[i] = (frame[i].toInt() or (1 shl (nbits and 7))).toByte()
        nbits++
        if (nbits == 0x39 * 8) { // frame type byte descrambled
            val t = (frame[0x38].toInt() and 0xFF) xor (MASK[0x38 % 64].toInt() and 0xFF)
            want = if (t == 0xF0) 518 else 320
        }
        if (nbits >= want * 8) { collecting = false; w = 0; parse(want) }
    }

    private fun u8(i: Int) = frame[i].toInt() and 0xFF
    private fun d(i: Int) = u8(i) xor (MASK[i % 64].toInt() and 0xFF) // descrambled byte

    private fun crc(start: Int, len: Int): Boolean {
        var crc = 0xFFFF
        for (k in start until start + len) {
            crc = crc xor (d(k) shl 8)
            for (j in 0 until 8) crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
        }
        return crc == (d(start + len) or (d(start + len + 1) shl 8))
    }

    private fun i32(i: Int) = d(i) or (d(i + 1) shl 8) or (d(i + 2) shl 16) or (d(i + 3) shl 24)
    private fun i16(i: Int) = (d(i) or (d(i + 1) shl 8)).toShort().toInt()

    private fun blocksOk(size: Int): Boolean {
        var pos = 0x39
        while (pos + 4 <= size) {
            val id = d(pos); val len = d(pos + 1)
            if (pos + 4 + len > size) break
            if (id != 0x76 && !crc(pos + 2, len)) return false
            pos += len + 4
        }
        return true
    }

    private fun rsPass(size: Int) {
        val ml = (size - 56) / 2
        val n = 24 + ml
        val cw = Array(2) { IntArray(n) }
        for (k in 0..1) {
            for (i in 0 until 24) cw[k][i] = d(8 + 24 * k + i)
            for (i in 0 until ml) cw[k][24 + i] = d(56 + 2 * i + k)
        }
        fun arr(k: Int, rev: Boolean) = if (rev) IntArray(n) { cw[k][n - 1 - it] } else cw[k].copyOf()
        if (rsVar < 0) {
            if (!blocksOk(size)) return
            for ((vi, v) in variants.withIndex()) {
                val rs = ReedSolomon(v.first)
                if (rs.clean(arr(0, v.second), n) && rs.clean(arr(1, v.second), n)) { rsVar = vi; rsCalibrated = true; return }
            }
            return
        }
        val (fcr, rev) = variants[rsVar]
        val rs = ReedSolomon(fcr)
        for (k in 0..1) {
            val a = arr(k, rev)
            val before = a.copyOf()
            val r = rs.decode(a, n)
            if (r <= 0) continue
            for (idx in 0 until n) if (a[idx] != before[idx]) {
                val ci = if (rev) n - 1 - idx else idx
                val off = if (ci < 24) 8 + 24 * k + ci else 56 + 2 * (ci - 24) + k
                frame[off] = (frame[off].toInt() xor (a[idx] xor before[idx])).toByte()
            }
            rsFixed += r
        }
    }

    private fun parse(size: Int) {
        rsPass(size)
        var pos = 0x39
        var gotPos = false
        while (pos + 4 <= size) {
            val id = d(pos); val len = d(pos + 1)
            if (pos + 4 + len > size) break
            val ok = crc(pos + 2, len)
            when (id) {
                0x79 -> if (ok && len >= 10) {
                    frameNo = d(pos + 2) or (d(pos + 3) shl 8)
                    serial = String(CharArray(8) { d(pos + 4 + it).toChar() }).filter { it.isLetterOrDigit() }
                }
                0x7B -> if (len >= 18) {
                    val x = i32(pos + 2) / 100.0; val y = i32(pos + 6) / 100.0; val z = i32(pos + 10) / 100.0
                    val r = sqrt(x * x + y * y + z * z)
                    val sats = if (len > 18) d(pos + 20) else 0
                    if (ok || (r in 6_340_000.0..6_460_000.0 && sats in 3..24)) {
                        val vx = i16(pos + 14) / 100.0; val vy = i16(pos + 16) / 100.0
                        val (lat, lon, alt) = geodetic(x, y, z)
                        frames++
                        onFix(SondeFix(serial, frameNo, lat, lon, alt, hypot(vx, vy), sats, System.currentTimeMillis()))
                        gotPos = true
                    }
                }
            }
            pos += len + 4
        }
    }

    companion object {
        private val HEADER_BYTES = byteArrayOf(0x10, 0xB6.toByte(), 0xCA.toByte(), 0x11, 0x22, 0x96.toByte(), 0x12, 0xF8.toByte())
        private val HEADER = 0xF812962211CAB610uL.toLong()
        private val MASK = intArrayOf(
            0x96, 0x83, 0x3E, 0x51, 0xB1, 0x49, 0x08, 0x98, 0x32, 0x05, 0x59, 0x0E, 0xF9, 0x44, 0xC6, 0x26,
            0x21, 0x60, 0xC2, 0xEA, 0x79, 0x5D, 0x6D, 0xA1, 0x54, 0x69, 0x47, 0x0C, 0xDC, 0xE8, 0x5C, 0xF1,
            0xF7, 0x76, 0x82, 0x7F, 0x07, 0x99, 0xA2, 0x2C, 0x93, 0x7C, 0x30, 0x63, 0xF5, 0x10, 0x2E, 0x61,
            0xD0, 0xBC, 0xB4, 0xB6, 0x06, 0xAA, 0xF4, 0x23, 0x78, 0x6E, 0x3B, 0xAE, 0xBF, 0x7B, 0x4C, 0xC1,
        ).map { it.toByte() }.toByteArray()

        /** WGS84 ECEF (m) -> latitude, longitude (deg), altitude (m). */
        fun geodetic(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
            val a = 6378137.0; val f = 1 / 298.257223563; val e2 = f * (2 - f)
            val p = hypot(x, y)
            var lat = atan2(z, p * (1 - e2))
            var h = 0.0
            for (k in 0 until 6) {
                val n = a / sqrt(1 - e2 * sin(lat) * sin(lat))
                h = p / cos(lat) - n
                lat = atan2(z, p * (1 - e2 * n / (n + h)))
            }
            return Triple(Math.toDegrees(lat), Math.toDegrees(atan2(y, x)), h)
        }
    }
}
