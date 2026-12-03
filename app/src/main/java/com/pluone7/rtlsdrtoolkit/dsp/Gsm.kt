package com.pluone7.rtlsdrtoolkit.dsp

/**
 * Passive decoder for the public GSM broadcast channel (BCCH): synchronisation burst (BSIC, frame number) and
 * system information (MCC, MNC, LAC, Cell ID). Only the unencrypted broadcast that every phone reads is decoded.
 * Traffic, calls and SMS are encrypted and are never touched.
 *
 * Input is complex baseband at [FS] (4 samples per GSM symbol) centred on a BCCH carrier.
 * The algorithm was validated against a Python GMSK simulation (18/18 captures decoded at 10-25 dB SNR, +-20 ppm).
 */
object Gsm {
    const val FS = 4.0 * 270833.333
    private const val SPF = 5000 // samples per TDMA frame (1250 symbols)

    data class Result(
        val bsic: Int = -1, val mcc: Int = -1, val mnc: Int = -1, val lac: Int = -1, val cellId: Int = -1,
        val offsetHz: Double = 0.0, val blocks: Int = 0, val error: String? = null,
    ) {
        val complete get() = cellId >= 0 && mcc >= 0
    }

    private const val SCH_LOW = (1 shl 8) or (1 shl 6) or (1 shl 5) or (1 shl 4) or (1 shl 2) or 1
    private const val FIRE_LOW = (1L shl 26) or (1L shl 23) or (1L shl 17) or (1L shl 3) or 1L

    private fun polyRem(bits: IntArray, from: Int, count: Int, low: Long, deg: Int): Long {
        var reg = 0L
        val mask = (1L shl deg) - 1
        for (i in from until from + count) {
            val fb = ((reg shr (deg - 1)) and 1L) xor bits[i].toLong()
            reg = (reg shl 1) and mask
            if (fb == 1L) reg = reg xor low
        }
        return reg
    }

    /** Soft Viterbi for the GSM rate-1/2 K=5 code. llr > 0 means bit 0. Returns n = llr.size/2 decoded bits. */
    private fun viterbi(llr: DoubleArray): IntArray {
        val n = llr.size / 2
        val neg = -1e18
        var pm = DoubleArray(16) { neg }; pm[0] = 0.0
        val prev = Array(n) { IntArray(16) }
        val inb = Array(n) { IntArray(16) }
        for (t in 0 until n) {
            val y0 = llr[2 * t]; val y1 = llr[2 * t + 1]
            val npm = DoubleArray(16) { neg }
            for (s in 0 until 16) {
                if (pm[s] == neg) continue
                val u1 = (s shr 3) and 1; val u3 = (s shr 1) and 1; val u4 = s and 1
                for (u in 0..1) {
                    val c0 = u xor u3 xor u4
                    val c1 = u xor u1 xor u3 xor u4
                    val m = pm[s] + y0 * (1 - 2 * c0) + y1 * (1 - 2 * c1)
                    val ns = (u shl 3) or (s shr 1)
                    if (m > npm[ns]) { npm[ns] = m; prev[t][ns] = s; inb[t][ns] = u }
                }
            }
            pm = npm
        }
        val out = IntArray(n)
        var s = 0
        for (t in n - 1 downTo 0) { out[t] = inb[t][s]; s = prev[t][s] }
        return out
    }

    // ---- FCCH ----
    private class Fcch(val start: Int, val dfHz: Double)

    private fun fcchFind(i: FloatArray, q: FloatArray, n: Int): List<Fcch> {
        val L = 64
        val cr = DoubleArray(n + 1); val ci = DoubleArray(n + 1); val ce = DoubleArray(n + 1)
        val zr = DoubleArray(n); val zi = DoubleArray(n)
        for (k in 1 until n) {
            val a = i[k].toDouble(); val b = q[k].toDouble(); val c = i[k - 1].toDouble(); val d = q[k - 1].toDouble()
            val re = a * c + b * d; val im = b * c - a * d
            zr[k - 1] = re; zi[k - 1] = im
            cr[k] = cr[k - 1] + re; ci[k] = ci[k - 1] + im
            ce[k] = ce[k - 1] + Math.sqrt((a * a + b * b) * (c * c + d * d))
        }
        // cumulative arrays are indexed so that sum over z[x until x+L] = cr[x+L]-cr[x]; shift by one for convenience
        val out = ArrayList<Fcch>()
        val m = n - 1 - L
        var k = 0
        val target = Math.PI / 8
        fun ok(x: Int): Boolean {
            val sr = cr[x + L] - cr[x]; val si = ci[x + L] - ci[x]; val se = ce[x + L] - ce[x]
            if (Math.hypot(sr, si) / (se + 1e-12) <= 0.8) return false
            return Math.abs(Math.atan2(si, sr) - target) < 0.15
        }
        while (k < m) {
            if (ok(k)) {
                var j = k
                while (j < m && ok(j)) j++
                if (j - k > 350) {
                    val t0 = (k + (j - 528)) / 2
                    var sr = 0.0; var si = 0.0
                    for (x in t0 + 60 until t0 + 470) if (x in 0 until n - 1) { sr += zr[x]; si += zi[x] }
                    val df = Math.atan2(si, sr) * FS / (2 * Math.PI) - 67708.333
                    out += Fcch(t0, df)
                }
                k = j
            } else k++
        }
        return out
    }

    // ---- burst demodulation ----
    private class Soft(val r: DoubleArray)

    private fun demodBurst(i: FloatArray, q: FloatArray, n: Int, start: Int, rot: Int): Soft? {
        if (start < 1 || start + 4 * 147 + 1 >= n) return null
        val zr = DoubleArray(148); val zi = DoubleArray(148)
        for (k in 0 until 148) {
            val p = start + 4 * k
            val yr = 0.25 * i[p - 1] + 0.5 * i[p] + 0.25 * i[p + 1]
            val yi = 0.25 * q[p - 1] + 0.5 * q[p] + 0.25 * q[p + 1]
            val ang = -rot * Math.PI / 2 * k
            val c = Math.cos(ang); val s = Math.sin(ang)
            zr[k] = yr * c - yi * s; zi[k] = yr * s + yi * c
        }
        var c2r = 0.0; var c2i = 0.0
        for (k in 0 until 148) { c2r += zr[k] * zr[k] - zi[k] * zi[k]; c2i += 2 * zr[k] * zi[k] }
        val th = Math.atan2(c2i, c2r) / 2
        val ct = Math.cos(-th); val st = Math.sin(-th)
        val r = DoubleArray(148)
        for (k in 0 until 148) r[k] = zr[k] * ct - zi[k] * st
        var tail = 0.0
        for (k in 0..2) tail += r[k]
        for (k in 145..147) tail += r[k]
        if (tail < 0) for (k in 0 until 148) r[k] = -r[k]
        var ab = 0.0
        for (k in 0 until 148) ab += Math.abs(r[k])
        ab = ab / 148 + 1e-12
        for (k in 0 until 148) r[k] /= ab
        return Soft(r)
    }

    private fun qualityOf(i: FloatArray, q: FloatArray, start: Int, rot: Int): Double {
        // coherence of the squared signal; used only to pick between neighbouring sample phases
        var c2r = 0.0; var c2i = 0.0; var pw = 0.0
        for (k in 0 until 148) {
            val p = start + 4 * k
            val yr = 0.25 * i[p - 1] + 0.5 * i[p] + 0.25 * i[p + 1]
            val yi = 0.25 * q[p - 1] + 0.5 * q[p] + 0.25 * q[p + 1]
            val ang = -rot * Math.PI / 2 * k
            val c = Math.cos(ang); val s = Math.sin(ang)
            val a = yr * c - yi * s; val b = yr * s + yi * c
            c2r += a * a - b * b; c2i += 2 * a * b; pw += a * a + b * b
        }
        return Math.hypot(c2r, c2i) / (pw + 1e-12)
    }

    private class Sch(val start: Int, val rot: Int, val ncc: Int, val bcc: Int, val fn: Int)

    private fun schTry(i: FloatArray, q: FloatArray, n: Int, t0: Int): Sch? {
        for (off in -8..9) for (rot in intArrayOf(1, -1)) {
            val s = demodBurst(i, q, n, t0 + SPF + off, rot) ?: continue
            val llr = DoubleArray(78)
            for (k in 0 until 39) { llr[k] = s.r[3 + k]; llr[39 + k] = s.r[106 + k] }
            val dec = viterbi(llr)
            val info = dec.copyOfRange(0, 25)
            var par = 0L
            for (k in 25 until 35) par = par * 2 + dec[k]
            if ((polyRem(info, 0, 25, SCH_LOW.toLong(), 10) xor 0x3FF) != par) continue
            val ncc = info[7] * 4 + info[6] * 2 + info[5]
            val bcc = info[4] * 4 + info[3] * 2 + info[2]
            var t1 = 0
            for (idx in intArrayOf(1, 0, 15, 14, 13, 12, 11, 10, 9, 8, 23)) t1 = t1 * 2 + info[idx]
            var t2 = 0
            for (idx in 22 downTo 18) t2 = t2 * 2 + info[idx]
            val t3p = info[17] * 4 + info[16] * 2 + info[24]
            if (t2 > 25 || t3p > 4 || t1 >= 2048) continue
            val t3 = 10 * t3p + 1
            val fn = 51 * ((t3 - t2 + 26) % 26) + t3 + 1326 * t1
            return Sch(t0 + SPF + off, rot, ncc, bcc, fn)
        }
        return null
    }

    private class Block(val bytes: IntArray, val firstPos: Int)

    private fun bcchBlock(i: FloatArray, q: FloatArray, n: Int, pos0: Int, rot: Int): Block? {
        val bursts = ArrayList<DoubleArray>(4)
        var first = 0
        var p = pos0
        for (b in 0 until 4) {
            var bestQ = -1.0; var best: Soft? = null; var bp = p
            for (off in -1..1) {
                val st = p + off
                if (st < 1 || st + 4 * 147 + 1 >= n) continue
                val qq = qualityOf(i, q, st, rot)
                if (qq > bestQ) { bestQ = qq; bp = st }
            }
            best = demodBurst(i, q, n, bp, rot) ?: return null
            if (b == 0) first = bp
            bursts += best.r
            p = bp + SPF
        }
        val llr = DoubleArray(456)
        for (k in 0 until 456) {
            val b = k % 4
            val j = 2 * ((49 * k) % 57) + ((k % 8) / 4)
            llr[k] = bursts[b][if (j < 57) 3 + j else j + 31]
        }
        val dec = viterbi(llr)
        var par = 0L
        for (k in 184 until 224) par = par * 2 + dec[k]
        if ((polyRem(dec, 0, 184, FIRE_LOW, 40) xor ((1L shl 40) - 1)) != par) return null
        val by = IntArray(23) { x -> var v = 0; for (bit in 0 until 8) v = v * 2 + dec[8 * x + bit]; v }
        return Block(by, first)
    }

    private fun laiParse(b: IntArray, o: Int): IntArray {
        val mcc = (b[o] and 15) * 100 + (b[o] shr 4) * 10 + (b[o + 1] and 15)
        val m3 = b[o + 1] shr 4
        var mnc = (b[o + 2] and 15) * 10 + (b[o + 2] shr 4)
        if (m3 != 15) mnc = (b[o + 2] and 15) * 100 + (b[o + 2] shr 4) * 10 + m3
        return intArrayOf(mcc, mnc, (b[o + 3] shl 8) or b[o + 4])
    }

    /** [iq] is the capture centred on the carrier at [centerHz]. Arrays are modified (derotated). */
    fun decode(iArr: FloatArray, qArr: FloatArray, n: Int, centerHz: Double): Result {
        // remove the RTL-SDR DC spike
        var mi = 0.0; var mq = 0.0
        for (k in 0 until n) { mi += iArr[k]; mq += qArr[k] }
        mi /= n; mq /= n
        for (k in 0 until n) { iArr[k] -= mi.toFloat(); qArr[k] -= mq.toFloat() }
        val f = fcchFind(iArr, qArr, n)
        if (f.isEmpty()) return Result(error = "no FCCH in capture")
        val dfs = f.map { it.dfHz }.sorted()
        val df = dfs[dfs.size / 2]
        // derotate by the measured offset
        val w = -2 * Math.PI * df / FS
        val cw = Math.cos(w); val sw = Math.sin(w)
        var cr = 1.0; var ci = 0.0
        for (k in 0 until n) {
            val a = iArr[k].toDouble(); val b = qArr[k].toDouble()
            iArr[k] = (a * cr - b * ci).toFloat(); qArr[k] = (a * ci + b * cr).toFloat()
            val nr = cr * cw - ci * sw; val ni = cr * sw + ci * cw
            cr = nr; ci = ni
            if (k and 0xFFFF == 0xFFFF) { val m = Math.hypot(cr, ci); cr /= m; ci /= m }
        }
        var sch: Sch? = null
        for (x in f) { sch = schTry(iArr, qArr, n, x.start); if (sch != null) break }
        if (sch == null) return Result(offsetHz = df, error = "FCCH found but SCH not decodable (weak signal?)")
        var res = Result(bsic = sch.ncc * 8 + sch.bcc, offsetHz = df)
        val eps = -df / centerHz
        var lastFn = sch.fn; var lastPos = sch.start.toDouble()
        val first = sch.fn + (((2 - sch.fn) % 51) + 51) % 51
        var blocks = 0
        var fn = first
        while (fn < first + 51 * 12) {
            val pos = lastPos + (fn - lastFn) * SPF / (1 + eps)
            if (pos > n - 5.0 * SPF - 20) break
            val b = bcchBlock(iArr, qArr, n, Math.round(pos).toInt(), sch.rot)
            if (b != null) {
                blocks++; lastFn = fn; lastPos = b.firstPos.toDouble()
                val by = b.bytes
                if (by[2] == 0x1B) {
                    val l = laiParse(by, 5)
                    return res.copy(mcc = l[0], mnc = l[1], lac = l[2], cellId = (by[3] shl 8) or by[4], blocks = blocks)
                } else if (by[2] == 0x1C && res.mcc < 0) {
                    val l = laiParse(by, 3)
                    res = res.copy(mcc = l[0], mnc = l[1], lac = l[2])
                }
            }
            fn += 51
        }
        return res.copy(blocks = blocks, error = if (res.mcc < 0) "SCH ok but no system information decoded" else null)
    }
}
