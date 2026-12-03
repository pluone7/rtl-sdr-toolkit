package com.pluone7.rtlsdrtoolkit.dsp

import android.graphics.Bitmap

/** NOAA APT image decoder: 48 kHz FM-demodulated audio in, 2080-pixel lines out. */
class AptDecoder(private val onLine: () -> Unit) {
    val width = 2080
    private val maxRows = 1800
    val bitmap: Bitmap = Bitmap.createBitmap(width, maxRows, Bitmap.Config.ARGB_8888)
    @Volatile var rows = 0; private set

    private val lp = Taps.lowpass(101, 2000.0, 48000.0)
    private val histI = FloatArray(lp.size); private val histQ = FloatArray(lp.size)
    private var hp = 0
    private var t = 0
    private val cosT = FloatArray(20) { Math.cos(2 * Math.PI * 2400.0 * it / 48000).toFloat() } // period 20 samples
    private val sinT = FloatArray(20) { Math.sin(2 * Math.PI * 2400.0 * it / 48000).toFloat() }
    private var frac = 0.0
    private val step = 48000.0 / 4160.0
    private var prevEnv = 0f

    private var buf = FloatArray(width * 4)
    private var len = 0
    private var synced = false
    private var lo = 0.1f
    private var hi = 0.9f
    private val sync = FloatArray(28) { if ((it / 2) % 2 == 0) 1f else -1f }
    private val row = IntArray(width)

    fun process(a: FloatArray, n: Int) {
        for (k in 0 until n) {
            val x = a[k]
            histI[hp] = x * cosT[t]; histQ[hp] = x * sinT[t]
            hp = (hp + 1) % lp.size; t = (t + 1) % 20
            var si = 0f; var sq = 0f
            var idx = hp
            for (j in lp.indices) { si += lp[j] * histI[idx]; sq += lp[j] * histQ[idx]; idx++; if (idx == lp.size) idx = 0 }
            val env = 2f * Math.sqrt((si * si + sq * sq).toDouble()).toFloat()
            // resample envelope to 4160 px/s
            while (frac < 1.0) {
                push((prevEnv + (env - prevEnv) * frac.toFloat()))
                frac += step
            }
            frac -= 1.0
            prevEnv = env
        }
    }

    private fun push(v: Float) {
        if (len == buf.size) buf = buf.copyOf(buf.size * 2)
        buf[len++] = v
        val need = if (!synced) width * 2 + 40 else width + 120
        if (len >= need) emit()
    }

    private fun emit() {
        val span = if (!synced) width else 80
        var best = -1e9f; var bi = 0
        for (o in 0 until span) {
            var c = 0f
            for (k in 0 until 28) c += sync[k] * buf[o + k]
            if (c > best) { best = c; bi = o }
        }
        var mn = 1e9f; var mx = -1e9f
        for (k in 0 until width) { val v = buf[bi + k]; if (v < mn) mn = v; if (v > mx) mx = v }
        lo = lo * 0.98f + mn * 0.02f; hi = hi * 0.98f + mx * 0.02f
        val range = (hi - lo).coerceAtLeast(1e-6f)
        for (k in 0 until width) {
            val g = (((buf[bi + k] - lo) / range) * 255f).toInt().coerceIn(0, 255)
            row[k] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        val y = if (rows < maxRows) rows else { // scroll
            val all = IntArray(width * (maxRows - 1))
            bitmap.getPixels(all, 0, width, 0, 1, width, maxRows - 1)
            bitmap.setPixels(all, 0, width, 0, 0, width, maxRows - 1)
            maxRows - 1
        }
        bitmap.setPixels(row, 0, width, 0, y, width, 1)
        if (rows < maxRows) rows++
        val consumed = bi + width - 40
        System.arraycopy(buf, consumed, buf, 0, len - consumed)
        len -= consumed
        synced = true
        onLine()
    }
}

/** Detects GSM FCCH bursts (a pure tone 67.7 kHz above the carrier, ~0.55 ms every ~46 ms) in 2 Msps IQ. */
class FcchDetector {
    private val fir = ComplexFir(Taps.lowpass(63, 100_000.0, 2_000_000.0), 8)
    private var aI = FloatArray(0); private var aQ = FloatArray(0)
    private var bI = FloatArray(0); private var bQ = FloatArray(0)
    private val w = 100
    private val ring = FloatArray(w)
    private var ri = 0
    private var sum = 0.0
    private var sumSq = 0.0
    private var pI = 0f; private var pQ = 0f
    private var index = 0L
    private var lastHit = -100000L
    var hits = 0; private set
    private var offSum = 0.0
    val offsetHz: Double get() = if (hits > 0) offSum / hits else 0.0

    fun reset() { hits = 0; offSum = 0.0; lastHit = -100000L }

    fun feed(buf: ByteArray, len: Int) {
        val n = len / 2
        if (aI.size < n) { aI = FloatArray(n); aQ = FloatArray(n); bI = FloatArray(n / 8 + 16); bQ = FloatArray(n / 8 + 16) }
        for (k in 0 until n) {
            aI[k] = ((buf[2 * k].toInt() and 0xFF) - 127.5f) / 127.5f
            aQ[k] = ((buf[2 * k + 1].toInt() and 0xFF) - 127.5f) / 127.5f
        }
        val m = fir.process(aI, aQ, n, bI, bQ)
        for (k in 0 until m) {
            val i = bI[k]; val q = bQ[k]
            val ang = Math.atan2((q * pI - i * pQ).toDouble(), (i * pI + q * pQ).toDouble())
            pI = i; pQ = q
            val f = (ang * 250_000.0 / (2 * Math.PI)).toFloat()
            sum += f - ring[ri]; sumSq += f.toDouble() * f - ring[ri].toDouble() * ring[ri]
            ring[ri] = f; ri = (ri + 1) % w; index++
            if (index > w) {
                val mean = sum / w
                val std = Math.sqrt((sumSq / w - mean * mean).coerceAtLeast(0.0))
                if (Math.abs(mean - 67_708.0) < 30_000 && std < 8_000 && index - lastHit > 3000) {
                    hits++; offSum += mean - 67_708.0; lastHit = index
                }
            }
        }
    }
}
