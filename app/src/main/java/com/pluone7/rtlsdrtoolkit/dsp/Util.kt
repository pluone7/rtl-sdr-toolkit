package com.pluone7.rtlsdrtoolkit.dsp

import kotlin.math.log10
import kotlin.math.pow

object Util {
    /** Mean power (dB) of the bins within +/- [halfBins] of the centre bin of a 1024-bin spectrum. */
    fun bandDb(db: FloatArray, halfBins: Int): Float {
        val c = db.size / 2
        var s = 0.0
        var n = 0
        for (i in (c - halfBins)..(c + halfBins)) { s += 10.0.pow(db[i] / 10.0); n++ }
        return (10 * log10(s / n + 1e-15)).toFloat()
    }

    fun median(a: FloatArray): Float { val c = a.copyOf(); c.sort(); return c[c.size / 2] }
}

/** Morse decoder fed with 48 kHz audio containing a tone near [toneHz]. */
class CwDecoder(private val toneHz: Double = 700.0, private val onText: (String) -> Unit) {
    private val block = 480
    private val buf = FloatArray(block)
    private var fill = 0
    private var peak = 1e-6
    private var on = false
    private var run = 0
    private var unit = 6.0
    private val sym = StringBuilder()
    private val coef = 2 * Math.cos(2 * Math.PI * toneHz / 48000.0)

    fun process(a: FloatArray, n: Int) {
        for (i in 0 until n) {
            buf[fill++] = a[i]
            if (fill == block) { fill = 0; blockDone() }
        }
    }

    private fun blockDone() {
        var s1 = 0.0; var s2 = 0.0
        for (x in buf) { val s = x + coef * s1 - s2; s2 = s1; s1 = s }
        val p = (s1 * s1 + s2 * s2 - coef * s1 * s2) / (block.toDouble() * block)
        peak = maxOf(p, peak * 0.999)
        val isOn = p > peak * 0.3 && p > 1e-5
        if (isOn == on) { run++; if (!on) gap() ; return }
        if (on) {
            val ch = if (run < 2 * unit) '.' else '-'
            unit = (unit * 0.8 + 0.2 * (if (ch == '.') run.toDouble() else run / 3.0)).coerceIn(2.0, 30.0)
            sym.append(ch)
        }
        on = isOn; run = 1
    }

    private fun gap() {
        if (sym.isEmpty()) return
        if (run >= 2 * unit) { flush(); if (run >= 5 * unit) { onText(" "); run = 0 } }
    }

    private fun flush() { onText(MORSE[sym.toString()]?.toString() ?: "?"); sym.setLength(0) }

    companion object {
        private val MORSE = mapOf(
            ".-" to 'A', "-..." to 'B', "-.-." to 'C', "-.." to 'D', "." to 'E', "..-." to 'F', "--." to 'G',
            "...." to 'H', ".." to 'I', ".---" to 'J', "-.-" to 'K', ".-.." to 'L', "--" to 'M', "-." to 'N',
            "---" to 'O', ".--." to 'P', "--.-" to 'Q', ".-." to 'R', "..." to 'S', "-" to 'T', "..-" to 'U',
            "...-" to 'V', ".--" to 'W', "-..-" to 'X', "-.--" to 'Y', "--.." to 'Z',
            "-----" to '0', ".----" to '1', "..---" to '2', "...--" to '3', "....-" to '4', "....." to '5',
            "-...." to '6', "--..." to '7', "---.." to '8', "----." to '9', ".-.-.-" to '.', "--..--" to ',',
            "..--.." to '?', "-..-." to '/',
        )
    }
}
