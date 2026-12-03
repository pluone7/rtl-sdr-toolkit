package com.pluone7.rtlsdrtoolkit.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sqrt

/** Demodulation modes. [narrow] modes are filtered at 48 kHz, wide ones at 240 kHz. */
enum class Demod(
    val label: String,
    val narrow: Boolean,
    val chHz: Double,       // channel low-pass cutoff (narrow) or RF cutoff (wide)
    val audHz: Double,      // audio low-pass cutoff
    val devHz: Double,      // FM deviation used to scale the discriminator
    val shiftHz: Double = 0.0, // SSB passband centre offset
) {
    WFM("WFM", false, 100_000.0, 15_000.0, 75_000.0),
    APT("APT", false, 25_000.0, 5_000.0, 17_000.0),
    NFM("NFM", true, 8_000.0, 3_500.0, 5_000.0),
    DATA("DATA", true, 13_000.0, 11_500.0, 3_000.0),
    AM("AM", true, 5_000.0, 4_500.0, 0.0),
    USB("USB", true, 1_200.0, 2_800.0, 0.0, 1_500.0),
    LSB("LSB", true, 1_200.0, 2_800.0, 0.0, -1_500.0),
    CW("CW", true, 250.0, 1_000.0, 0.0, 700.0),
}

/**
 * IQ (u8 at [sampleRate], default 1.2 Msps) -> 48 kHz mono float audio.
 * [offsetHz] shifts the input before filtering (negative moves the wanted signal down to 0).
 */
class Receiver(
    val mode: Demod,
    private val sampleRate: Int = 1_200_000,
    offsetHz: Double = 0.0,
    private val onAudio: (FloatArray, Int) -> Unit,
) {
    @Volatile var squelchDb = -200.0
    @Volatile var rfDb = -120.0
        private set

    private val nco0 = if (offsetHz != 0.0) Nco(offsetHz, sampleRate.toDouble()) else null
    private val stage1 = ComplexFir(Taps.lowpass(31, 110_000.0, sampleRate.toDouble()), sampleRate / 240_000)
    private val pre = if (mode.shiftHz != 0.0) Nco(-mode.shiftHz, 240_000.0) else null
    private val post = if (mode.shiftHz != 0.0) Nco(mode.shiftHz, 48_000.0) else null
    private val ch = if (mode.narrow) ComplexFir(Taps.lowpass(255, mode.chHz, 240_000.0), 5) else null
    private val aud = RealFir(
        if (mode.narrow) Taps.lowpass(65, mode.audHz, 48_000.0) else Taps.lowpass(31, mode.audHz, 240_000.0),
        if (mode.narrow) 1 else 5,
    )

    private var inI = FloatArray(0); private var inQ = FloatArray(0)
    private var aI = FloatArray(0); private var aQ = FloatArray(0)
    private var bI = FloatArray(0); private var bQ = FloatArray(0)
    private var x = FloatArray(0); private var y = FloatArray(0)
    private var pI = 0f; private var pQ = 0f
    private var deemph = 0f
    private var dc = 0f
    private var agc = 0.1f
    private val deemphA = (1 - exp(-1.0 / (50e-6 * 240_000.0))).toFloat()

    private fun ensure(n: Int) {
        if (inI.size >= n) return
        val m = n + 16
        inI = FloatArray(m); inQ = FloatArray(m)
        val m1 = m / (sampleRate / 240_000) + 16
        aI = FloatArray(m1); aQ = FloatArray(m1); bI = FloatArray(m1); bQ = FloatArray(m1)
        x = FloatArray(m1); y = FloatArray(m1)
    }

    fun process(iq: ByteArray, len: Int) {
        val n = len / 2
        ensure(n)
        for (k in 0 until n) {
            inI[k] = ((iq[2 * k].toInt() and 0xFF) - 127.5f) / 127.5f
            inQ[k] = ((iq[2 * k + 1].toInt() and 0xFF) - 127.5f) / 127.5f
        }
        nco0?.mix(inI, inQ, n)
        val n1 = stage1.process(inI, inQ, n, aI, aQ)
        if (n1 == 0) return
        val outN: Int
        if (!mode.narrow) {
            val scale = (240_000.0 / (2 * PI * mode.devHz)).toFloat()
            var p = 0.0
            for (k in 0 until n1) {
                val i = aI[k]; val q = aQ[k]
                p += (i * i + q * q)
                val re = i * pI + q * pQ
                val im = q * pI - i * pQ
                pI = i; pQ = q
                var d = atan2(im, re) * scale
                if (mode == Demod.WFM) { deemph += deemphA * (d - deemph); d = deemph }
                x[k] = d
            }
            rfDb = 10 * log10(p / n1 + 1e-12)
            outN = aud.process(x, n1, y)
        } else {
            pre?.mix(aI, aQ, n1)
            val n2 = ch!!.process(aI, aQ, n1, bI, bQ)
            if (n2 == 0) return
            post?.mix(bI, bQ, n2)
            var p = 0.0
            val devScale = if (mode.devHz > 0) (48_000.0 / (2 * PI * mode.devHz)).toFloat() else 0f
            for (k in 0 until n2) {
                val i = bI[k]; val q = bQ[k]
                p += (i * i + q * q)
                when (mode) {
                    Demod.NFM, Demod.DATA -> {
                        val re = i * pI + q * pQ
                        val im = q * pI - i * pQ
                        pI = i; pQ = q
                        x[k] = atan2(im, re) * devScale
                    }
                    Demod.AM -> {
                        val e = hypot(i, q)
                        dc += 0.001f * (e - dc)
                        x[k] = e - dc
                    }
                    else -> x[k] = i // USB/LSB/CW: real part after shifting back
                }
            }
            rfDb = 10 * log10(p / n2 + 1e-12)
            outN = aud.process(x, n2, y)
            if (mode == Demod.AM || mode == Demod.USB || mode == Demod.LSB || mode == Demod.CW) {
                for (k in 0 until outN) {
                    val a = abs(y[k])
                    agc = if (a > agc) agc + 0.01f * (a - agc) else agc * 0.99995f
                    y[k] = y[k] / (agc * 2f + 1e-4f) * 0.5f
                }
            }
        }
        if (rfDb < squelchDb) java.util.Arrays.fill(y, 0, outN, 0f)
        onAudio(y, outN)
    }
}
