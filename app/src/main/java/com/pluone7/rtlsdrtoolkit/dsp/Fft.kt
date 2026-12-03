package com.pluone7.rtlsdrtoolkit.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/** In-place radix-2 complex FFT with a Hann window and dB power output. */
class Fft(val size: Int) {
    private val cosT = FloatArray(size / 2) { cos(2.0 * PI * it / size).toFloat() }
    private val sinT = FloatArray(size / 2) { -sin(2.0 * PI * it / size).toFloat() }
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2.0 * PI * it / (size - 1))).toFloat() }
    private val rev = IntArray(size).also { r ->
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) r[i] = Integer.reverse(i) ushr (32 - bits)
    }
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val winPower = window.sumOf { (it * it).toDouble() }.toFloat()

    init { require(size >= 2 && size and (size - 1) == 0) { "size must be a power of 2" } }

    /**
     * [iq] holds interleaved unsigned 8-bit I/Q starting at [offset] (size*2 bytes).
     * Writes [size] dB values into [outDb], DC-centered (index size/2 = centre frequency).
     */
    fun powerDb(iq: ByteArray, offset: Int, outDb: FloatArray) {
        for (i in 0 until size) {
            val j = rev[i]
            val ii = ((iq[offset + 2 * i].toInt() and 0xFF) - 127.5f) / 127.5f
            val qq = ((iq[offset + 2 * i + 1].toInt() and 0xFF) - 127.5f) / 127.5f
            re[j] = ii * window[i]
            im[j] = qq * window[i]
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var start = 0
            while (start < size) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosT[k]; val wi = sinT[k]
                    val xr = re[j + half] * wr - im[j + half] * wi
                    val xi = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - xr; im[j + half] = im[j] - xi
                    re[j] += xr; im[j] += xi
                    k += step
                }
                start += len
            }
            len *= 2
        }
        for (i in 0 until size) {
            val p = (re[i] * re[i] + im[i] * im[i]) / winPower
            val shifted = (i + size / 2) % size
            outDb[shifted] = 10f * log10(p + 1e-12f)
        }
    }
}
