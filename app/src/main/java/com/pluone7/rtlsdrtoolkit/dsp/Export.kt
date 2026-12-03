package com.pluone7.rtlsdrtoolkit.dsp

import java.io.Writer
import java.util.Locale

object Export {
    /** One spectrum snapshot as CSV: frequency_hz,power_db. */
    fun spectrumCsv(w: Writer, centerHz: Long, sampleRate: Int, db: FloatArray) {
        w.write("frequency_hz,power_db\n")
        val n = db.size
        for (i in 0 until n) {
            val f = centerHz + ((i - n / 2).toDouble() / n * sampleRate).toLong()
            w.write(String.format(Locale.US, "%d,%.2f\n", f, db[i]))
        }
    }
}
