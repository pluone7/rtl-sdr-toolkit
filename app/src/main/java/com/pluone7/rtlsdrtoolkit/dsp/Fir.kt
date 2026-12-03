package com.pluone7.rtlsdrtoolkit.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object Taps {
    /** Hamming-windowed sinc low-pass, unity DC gain. [n] should be odd. */
    fun lowpass(n: Int, cutoffHz: Double, fs: Double): FloatArray {
        val m = n - 1
        val fc = cutoffHz / fs
        val t = DoubleArray(n)
        var sum = 0.0
        for (i in 0 until n) {
            val x = i - m / 2.0
            val s = if (x == 0.0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
            val w = 0.54 - 0.46 * cos(2 * PI * i / m)
            t[i] = s * w; sum += t[i]
        }
        return FloatArray(n) { (t[it] / sum).toFloat() }
    }
}

/** Decimating complex FIR with persistent state between blocks. */
class ComplexFir(private val taps: FloatArray, private val decim: Int) {
    private val h = taps.size - 1
    private val histI = FloatArray(h)
    private val histQ = FloatArray(h)
    private var bufI = FloatArray(0)
    private var bufQ = FloatArray(0)
    private var phase = 0

    fun process(inI: FloatArray, inQ: FloatArray, n: Int, outI: FloatArray, outQ: FloatArray): Int {
        val total = h + n
        if (bufI.size < total) { bufI = FloatArray(total); bufQ = FloatArray(total) }
        System.arraycopy(histI, 0, bufI, 0, h); System.arraycopy(inI, 0, bufI, h, n)
        System.arraycopy(histQ, 0, bufQ, 0, h); System.arraycopy(inQ, 0, bufQ, h, n)
        var o = 0
        var pos = phase
        val nt = taps.size
        while (pos + nt <= total) {
            var si = 0f; var sq = 0f
            for (k in 0 until nt) { val c = taps[k]; si += c * bufI[pos + k]; sq += c * bufQ[pos + k] }
            outI[o] = si; outQ[o] = sq; o++
            pos += decim
        }
        phase = pos - (total - h)
        System.arraycopy(bufI, total - h, histI, 0, h)
        System.arraycopy(bufQ, total - h, histQ, 0, h)
        return o
    }
}

/** Decimating real FIR. */
class RealFir(private val taps: FloatArray, private val decim: Int) {
    private val h = taps.size - 1
    private val hist = FloatArray(h)
    private var buf = FloatArray(0)
    private var phase = 0

    fun process(inp: FloatArray, n: Int, out: FloatArray): Int {
        val total = h + n
        if (buf.size < total) buf = FloatArray(total)
        System.arraycopy(hist, 0, buf, 0, h); System.arraycopy(inp, 0, buf, h, n)
        var o = 0
        var pos = phase
        val nt = taps.size
        while (pos + nt <= total) {
            var s = 0f
            for (k in 0 until nt) s += taps[k] * buf[pos + k]
            out[o++] = s
            pos += decim
        }
        phase = pos - (total - h)
        System.arraycopy(buf, total - h, hist, 0, h)
        return o
    }
}

/** Complex oscillator used to shift a signal by [freqHz] (positive shifts up). */
class Nco(freqHz: Double, fs: Double) {
    private var re = 1.0
    private var im = 0.0
    private val sr = cos(2 * PI * freqHz / fs)
    private val si = sin(2 * PI * freqHz / fs)

    fun mix(i: FloatArray, q: FloatArray, n: Int) {
        var r = re; var m = im
        for (k in 0 until n) {
            val a = i[k]; val b = q[k]
            i[k] = (a * r - b * m).toFloat()
            q[k] = (a * m + b * r).toFloat()
            val nr = r * sr - m * si
            m = r * si + m * sr
            r = nr
        }
        val mag = Math.sqrt(r * r + m * m)
        re = r / mag; im = m / mag
    }
}
