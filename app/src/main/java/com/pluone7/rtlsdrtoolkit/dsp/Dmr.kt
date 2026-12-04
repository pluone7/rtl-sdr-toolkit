package com.pluone7.rtlsdrtoolkit.dsp

/**
 * DMR (ETSI TS 102 361) burst detector for 12.5 kHz 4FSK at 4800 baud, fed with 48 kHz FM-discriminator audio.
 * It finds the 48-bit burst sync patterns (base/mobile, voice/data) and, for data bursts, tries to read the
 * colour code and data type from the Golay-protected slot-type field. It does NOT decode voice (AMBE+2 is a
 * proprietary vocoder) and does not read talkgroup or radio IDs.
 */
class DmrDetector(private val onBurst: (Burst) -> Unit) {
    data class Burst(val kind: String, val colorCode: Int, val dataType: String, val time: Long)

    private val SYNCS = mapOf(
        "Base station voice" to 0x755FD7DF75F7L, "Base station data" to 0xDFF57D75DF5DL,
        "Mobile voice" to 0x7F7D5DD57DFDL, "Mobile data" to 0xD5D7F77FD757L,
    )
    // dibit -> symbol level: 01 -> +3, 00 -> +1, 10 -> -1, 11 -> -3
    private val level = intArrayOf(1, 3, -1, -3)
    private val pats = SYNCS.mapValues { (_, v) -> FloatArray(24) { k -> level[((v shr (46 - 2 * k)) and 3).toInt()].toFloat() } }
    private val ring = FloatArray(10 * 160)
    private var pos = 0L
    private var mean = 0f
    private var lastHit = -100000L
    var bursts = 0; private set
    private val pend = ArrayList<Pair<Long, String>>() // sample index at which to read slot type, kind

    private fun at(i: Long) = ring[(i % ring.size).toInt()]
    private val names = arrayOf("PI header", "Voice LC header", "Terminator LC", "CSBK", "MBC header", "MBC cont.", "Data header", "Rate 1/2 data", "Rate 3/4 data", "Idle", "Rate 1 data")

    fun push(x: Float) {
        mean += 0.0005f * (x - mean)
        ring[(pos % ring.size).toInt()] = x - mean
        // slot type is read 5 symbols after the end of the sync
        val it = pend.iterator()
        while (it.hasNext()) {
            val (due, kind) = it.next()
            if (pos >= due) { it.remove(); slotType(due, kind) }
        }
        if (pos >= 240 && pos - lastHit > 1200) {
            var best = 0f; var bestKind = ""
            for ((kind, p) in pats) {
                var sxp = 0f; var sxx = 0f
                for (k in 0 until 24) { val s = at(pos - 10L * (23 - k)); sxp += s * p[k]; sxx += s * s }
                val c = sxp / Math.sqrt((sxx * 216.0).coerceAtLeast(1e-9)).toFloat() // pattern energy is 24*9
                if (c > best) { best = c; bestKind = kind }
            }
            if (best > 0.93f) {
                lastHit = pos; bursts++
                if (bestKind.endsWith("data")) pend += (pos + 10L * 5) to bestKind else onBurst(Burst(bestKind, -1, "", System.currentTimeMillis()))
            }
        }
        pos++
    }

    private fun dibit(i: Long): Int { // hard decision at sample i
        val v = at(i)
        return if (v > 0) (if (v > hiThr) 1 else 0) else (if (v < -hiThr) 3 else 2)
    }
    private val hiThr = 0.55f // approx 2/3 of the outer level once the signal is normalised near +-1 (refined in slotType)

    private fun slotType(endIdx: Long, kind: String) {
        // the sync ended at endIdx - 50; scale from the sync itself (outer levels are +-3)
        val syncEnd = endIdx - 50
        var a = 0f
        for (k in 0 until 24) a += Math.abs(at(syncEnd - 10L * (23 - k)))
        a /= 24f
        val thr = a * 2f / 3f
        fun db(i: Long): Int { val v = at(i); return if (v > 0) (if (v > thr) 1 else 0) else (if (v < -thr) 3 else 2) }
        val bits = IntArray(20)
        for (k in 0 until 5) { // 5 symbols before the sync, 5 after
            val d1 = db(syncEnd - 10L * (23 + 5 - k)); val d2 = db(syncEnd + 10L * (k + 1))
            bits[2 * k] = d1 shr 1; bits[2 * k + 1] = d1 and 1; bits[10 + 2 * k] = d2 shr 1; bits[11 + 2 * k] = d2 and 1
        }
        val r = Golay.decode(bits)
        if (r != null) onBurst(Burst(kind, r shr 4, names.getOrElse(r and 0xF) { "type ${r and 0xF}" }, System.currentTimeMillis()))
        else onBurst(Burst(kind, -1, "slot type unreadable", System.currentTimeMillis()))
    }
}

/** Golay(20,8) as used for the DMR slot type: shortened Golay(23,12) plus an overall parity bit. */
object Golay {
    private fun rem(v: Int): Int { // v has up to 23 bits; divide by g(x) = 0xC75
        var r = v
        for (b in 22 downTo 11) if ((r shr b) and 1 == 1) r = r xor (0xC75 shl (b - 11))
        return r and 0x7FF
    }
    private val table: IntArray = IntArray(256) { info ->
        val chk = rem(info shl 11) // 8 info bits in the low data positions, 11 check bits
        val w19 = (info shl 11) or chk
        (w19 shl 1) or (Integer.bitCount(w19) and 1)
    }
    /** returns (colorCode shl 4) or dataType if the nearest codeword is within distance 3, else null */
    fun decode(bits: IntArray): Int? {
        var w = 0
        for (b in bits) w = (w shl 1) or b
        var best = 99; var bi = 0
        for (i in 0 until 256) { val d = Integer.bitCount(w xor table[i]); if (d < best) { best = d; bi = i } }
        return if (best <= 3) bi else null
    }
}
