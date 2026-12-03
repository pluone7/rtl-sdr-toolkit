package com.pluone7.rtlsdrtoolkit.dsp

/** Reed-Solomon over GF(256) (polynomial 0x11d) with 24 parity symbols: corrects up to 12 byte errors. */
class ReedSolomon(private val fcr: Int) {
    companion object {
        const val R = 24
        private val EXP = IntArray(512)
        private val LOG = IntArray(256)
        init {
            var x = 1
            for (i in 0 until 255) { EXP[i] = x; LOG[x] = i; x = x shl 1; if (x and 256 != 0) x = x xor 0x11d }
            for (i in 255 until 512) EXP[i] = EXP[i - 255]
        }
        fun mul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]
        fun inv(a: Int) = EXP[255 - LOG[a]]
        fun eval(c: IntArray, n: Int, x: Int): Int { var r = 0; for (i in n - 1 downTo 0) r = mul(r, x) xor c[i]; return r }
    }

    /** c[i] is the coefficient of x^i (parity first). True if every syndrome is zero. */
    fun clean(c: IntArray, n: Int): Boolean {
        for (j in 0 until R) if (eval(c, n, EXP[(fcr + j) % 255]) != 0) return false
        return true
    }

    /** Corrects in place. Returns number of corrected bytes, or -1 if uncorrectable. */
    fun decode(c: IntArray, n: Int): Int {
        val s = IntArray(R) { eval(c, n, EXP[(fcr + it) % 255]) }
        if (s.all { it == 0 }) return 0
        var cc = IntArray(R + 1); cc[0] = 1
        var bb = IntArray(R + 1); bb[0] = 1
        var l = 0; var m = 1; var b = 1
        for (nn in 0 until R) {
            var d = s[nn]
            for (i in 1..l) d = d xor mul(cc[i], s[nn - i])
            if (d == 0) { m++; continue }
            val coef = mul(d, inv(b))
            if (2 * l <= nn) {
                val t = cc.copyOf()
                for (i in 0 until R + 1 - m) cc[i + m] = cc[i + m] xor mul(coef, bb[i])
                l = nn + 1 - l; bb = t; b = d; m = 1
            } else {
                for (i in 0 until R + 1 - m) cc[i + m] = cc[i + m] xor mul(coef, bb[i])
                m++
            }
        }
        if (l > R / 2) return -1
        val pos = ArrayList<Int>()
        for (p in 0 until n) if (eval(cc, l + 1, EXP[(255 - p) % 255]) == 0) pos += p
        if (pos.size != l) return -1
        val om = IntArray(R)
        for (i in 0 until R) for (j in 0..l) if (i + j < R) om[i + j] = om[i + j] xor mul(s[i], cc[j])
        val out = c.copyOf(n)
        for (p in pos) {
            val xinv = EXP[(255 - p) % 255]
            val num = eval(om, R, xinv)
            var den = 0
            var i = 1
            while (i <= l) { den = den xor mul(cc[i], EXP[((255 - p) * (i - 1)) % 255]); i += 2 }
            if (den == 0) return -1
            out[p] = out[p] xor mul(mul(num, inv(den)), EXP[(p * (((1 - fcr) % 255 + 255) % 255)) % 255])
        }
        if (!clean(out, n)) return -1
        System.arraycopy(out, 0, c, 0, n)
        return pos.size
    }
}
