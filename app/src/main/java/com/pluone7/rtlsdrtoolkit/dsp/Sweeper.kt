package com.pluone7.rtlsdrtoolkit.dsp

import com.pluone7.rtlsdrtoolkit.modules.HostApi

/**
 * rtl_power-style wideband sweep. Steps the dongle across [startHz, stopHz) at 2 Msps,
 * keeps the central 1.2 MHz of each step and stitches the result.
 * Call [feed] from the IQ callback; [onSweep] fires with the full power array after each pass.
 */
class Sweeper(
    private val host: HostApi,
    val startHz: Long,
    val stopHz: Long,
    private val onSweep: (FloatArray) -> Unit,
) {
    val rate = 2_000_000
    val binHz = rate / 1024.0
    private val usable = 1_200_000L
    private val fft = Fft(1024)
    private val db = FloatArray(1024)
    private val acc = FloatArray(1024)
    val nBins = ((stopHz - startHz) / binHz).toInt() + 1
    private val result = FloatArray(nBins) { -120f }
    private var step = 0
    private var skip = 2
    @Volatile var progress = 0f; private set
    @Volatile private var halted = false
    /** Call from [onSweep] to stop stepping (the caller takes over the tuner). */
    fun halt() { halted = true }

    private fun centerOf(k: Int) = startHz + usable / 2 + k * usable
    private val steps = (((stopHz - startHz) + usable - 1) / usable).toInt().coerceAtLeast(1)

    fun begin() { step = 0; skip = 2; host.device?.setCenterFreq(centerOf(0)) }

    fun feed(buf: ByteArray, len: Int) {
        if (skip > 0) { skip--; return }
        val frames = len / 2048
        if (frames == 0) return
        acc.fill(0f)
        for (f in 0 until frames) { fft.powerDb(buf, f * 2048, db); for (i in 0 until 1024) acc[i] += db[i] }
        val c = centerOf(step)
        for (j in 0 until 1024) {
            val f = c + ((j - 512) * binHz).toLong()
            if (f < c - usable / 2 || f >= c + usable / 2) continue
            val gi = ((f - startHz) / binHz).toInt()
            if (gi in 0 until nBins) result[gi] = acc[j] / frames
        }
        step++
        progress = step.toFloat() / steps
        if (step >= steps) { step = 0; onSweep(result.copyOf()); if (halted) return }
        skip = 2
        host.device?.setCenterFreq(centerOf(step))
    }

    fun freqOfBin(i: Int): Double = startHz + i * binHz

    /** Local maxima more than [aboveMedianDb] over the median, strongest first. */
    fun peaks(p: FloatArray, aboveMedianDb: Float = 8f, max: Int = 40): List<Pair<Double, Float>> {
        val med = Util.median(p)
        val out = ArrayList<Pair<Double, Float>>()
        for (i in 4 until p.size - 4) {
            val v = p[i]
            if (v < med + aboveMedianDb) continue
            var isMax = true
            for (k in -4..4) if (p[i + k] > v) { isMax = false; break }
            if (isMax) out += freqOfBin(i) to v
        }
        return out.sortedByDescending { it.second }.take(max)
    }
}
