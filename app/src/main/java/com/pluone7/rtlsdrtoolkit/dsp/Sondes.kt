package com.pluone7.rtlsdrtoolkit.dsp

/** Common interface for radiosonde decoders fed with 48 kHz FM-discriminator audio. */
interface SondeDecoder {
    fun push(x: Float)
    val syncs: Int
    val frames: Int
    val note: String
    val info: String get() = ""
}

/** Linear-interpolation resampler used to reach an integer number of samples per raw symbol. */
class LinResampler(private val inRate: Double, private val outRate: Double, private val emit: (Float) -> Unit) {
    private var prev = 0f
    private var t = 0.0 // position of next output sample in input-sample units relative to prev
    fun push(x: Float) {
        // outputs lie between prev (at 0) and x (at 1)
        while (t < 1.0) { emit(prev + (x - prev) * t.toFloat()); t += inRate / outRate }
        t -= 1.0; prev = x
    }
}

private fun plausible(lat: Double, lon: Double, alt: Double) =
    lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0) && alt in -500.0..60000.0

/**
 * Graw DFM-06/09/17 (2500 baud Manchester GFSK, 400-406 MHz). Frame: 16-bit header, then Hamming(8,4) protected,
 * interleaved blocks CONF (7 codewords), DAT1 and DAT2 (13 codewords each). Layout from the community decoder by
 * zilog80 (rs1729/RS dfm09mod.c). DFM has no CRC, so single-bit errors are corrected by Hamming and fixes are
 * accepted only if the position is plausible.
 */
class DfmDecoder(private val onFix: (SondeFix) -> Unit) : SondeDecoder {
    override var syncs = 0; private set
    override var frames = 0; private set
    override val note = "DFM: Hamming-corrected, no CRC; position plausibility check only"
    private val rs = LinResampler(48_000.0, 50_000.0) { slicer.push(it) }
    private val slicer: PhaseSlicer = PhaseSlicer(10, false) { sym(it) }
    private val HEAD = 0b10011010100110010101101001010101L // raw header, 32 symbols
    private var w = 0L
    private var inv = false
    private var collecting = false
    private val raw = IntArray(528)
    private var n = 0

    // state across frames
    private var mode = -1
    private var frnr = 0
    private var lat = Double.NaN; private var lon = Double.NaN; private var alt = Double.NaN
    private var hv = 0.0
    private val chX = IntArray(2) { -1 }

    override fun push(x: Float) = rs.push(x)

    private fun sym(b: Int) {
        if (!collecting) {
            w = ((w shl 1) or b.toLong()) and 0xFFFFFFFFL
            val d = java.lang.Long.bitCount(w xor HEAD)
            if (d <= 3 || d >= 29) { inv = d >= 29; collecting = true; n = 0; syncs++ }
            return
        }
        raw[n++] = if (inv) 1 - b else b
        if (n == 528) { collecting = false; w = 0; frame() }
    }

    private val he = intArrayOf(0x7, 0xB, 0xD, 0xE, 0x8, 0x4, 0x2, 0x1)
    private val hrows = intArrayOf(0b01111000, 0b10110100, 0b11010010, 0b11100001)

    /** returns nibble 0..15 or -1 if uncorrectable */
    private fun ham(bits: IntArray, o: Int): Int {
        var word = 0
        for (j in 0 until 8) word = (word shl 1) or bits[o + j]
        var syn = 0
        for (r in 0 until 4) syn = (syn shl 1) or (Integer.bitCount(word and hrows[r]) and 1)
        if (syn != 0) {
            val j = he.indexOf(syn)
            if (j < 0) return -1
            word = word xor (1 shl (7 - j))
        }
        return (word shr 4) and 0xF
    }

    private fun block(dec: IntArray, start: Int, L: Int): IntArray? {
        val tmp = IntArray(8 * L)
        for (i in 0 until L) for (j in 0 until 8) tmp[8 * i + j] = dec[start + L * j + i]
        val out = IntArray(L)
        for (i in 0 until L) { out[i] = ham(tmp, 8 * i); if (out[i] < 0) return null }
        return out
    }

    private fun bits(nib: IntArray, off: Int, len: Int): Long {
        var v = 0L
        for (k in off until off + len) v = (v shl 1) or ((nib[k / 4] shr (3 - k % 4)) and 1).toLong()
        return v
    }
    private fun s16(v: Long) = v.toShort().toInt()

    private fun frame() {
        val dec = IntArray(264) { raw[2 * it + 1] } // Manchester: second symbol of each pair (01 -> 1)
        block(dec, 0, 7)?.let { conf(it) }
        block(dec, 56, 13)?.let { dat(it) }
        block(dec, 160, 13)?.let { dat(it) }
    }

    private fun conf(nib: IntArray) {
        val sn2 = bits(nib, 0, 8).toInt()
        if ((sn2 and 0xF) == 0xC || (sn2 and 0xF) == 0) {
            val v = bits(nib, 8, 20).toInt()
            val hl = v and 0xF
            if (hl < 2) chX[hl] = (v shr 4) and 0xFFFF
        }
    }

    private fun dat(nib: IntArray) {
        val id = nib[12]
        if (id > 8) return
        if (id == 0) {
            val pm = bits(nib, 16, 8).toInt()
            mode = if (pm in 2..4) pm else -1
            frnr = bits(nib, 24, 8).toInt()
            if (mode == 3 || mode == 4) hv = s16(bits(nib, 32, 16)) / 100.0
        }
        if (mode < 2) return
        val g = mode >= 3
        when {
            !g && id == 2 -> { lat = bits(nib, 0, 32).toInt() / 1e7; hv = s16(bits(nib, 32, 16)) / 100.0 }
            !g && id == 3 -> lon = bits(nib, 0, 32).toInt() / 1e7
            !g && id == 4 -> { alt = bits(nib, 0, 32).toInt() / 100.0; fix() }
            g && id == 1 -> lat = bits(nib, 0, 32).toInt() / 1e7
            g && id == 2 -> lon = bits(nib, 0, 32).toInt() / 1e7
            g && id == 3 -> { alt = bits(nib, 0, 32).toInt() / 100.0; fix() }
        }
    }

    private fun fix() {
        if (!plausible(lat, lon, alt)) return
        val sn = if (chX[0] >= 0 && chX[1] >= 0) "DFM-%d".format(((chX[0].toLong() shl 16) or chX[1].toLong())) else "DFM"
        frames++
        onFix(SondeFix(sn, frnr, lat, lon, alt, Math.abs(hv), 0, System.currentTimeMillis()))
    }
}

/**
 * Meteomodem M10 / M10+ (about 9600 baud Manchester, differential, 400-406 MHz). Layout from rs1729/RS m10mod.c:
 * frame[0]=length (0x64 + aux), frame[1]=type (0x9F M10 Trimble, 0xAF M10+), big-endian fields, 16-bit checksum.
 */
class M10Decoder(private val onFix: (SondeFix) -> Unit) : SondeDecoder {
    override var syncs = 0; private set
    override var frames = 0; private set
    override val note = "M10/M10+: checksum implemented from the published algorithm; M20 not decoded"
    private val rs = LinResampler(48_000.0, 96_150.0) { slicer.push(it) }
    private val slicer = PhaseSlicer(5, false) { sym(it) }
    private val HEAD = 0b10011001100110010100110010011001L
    private var w = 0L
    private var inv = false
    private var collecting = false
    private val frame = IntArray(130)
    private var nbit = 0
    private var half = -1
    private var prevBit = 0
    private var want = 101

    override fun push(x: Float) = rs.push(x)

    private fun sym(b0: Int) {
        if (!collecting) {
            w = ((w shl 1) or b0.toLong()) and 0xFFFFFFFFL
            val d = java.lang.Long.bitCount(w xor HEAD)
            if (d <= 4 || d >= 28) { inv = d >= 28; collecting = true; nbit = 0; half = -1; prevBit = 0; want = 101; syncs++ }
            return
        }
        val b = if (inv) 1 - b0 else b0
        if (half < 0) { half = b; return }
        val bit = if (b > half) 1 else if (b < half) 0 else b // Manchester: 01 -> 1
        half = -1
        val dbit = if (bit == prevBit) 1 else 0 // differential: equal to previous -> 1
        prevBit = bit
        val byteI = nbit shr 3
        if ((nbit and 7) == 0) frame[byteI] = 0
        frame[byteI] = frame[byteI] or (dbit shl (7 - (nbit and 7)))
        nbit++
        if (nbit == 8) {
            val aux = frame[0] - 0x64
            if (aux < 0 || aux > 20) { collecting = false; w = 0; return }
            want = 101 + aux
        }
        if (nbit >= want * 8) { collecting = false; w = 0; parse(want) }
    }

    private fun checkOk(aux: Int): Boolean {
        var c = 0
        for (k in 0 until 0x63 + aux) c = upd(c, frame[k])
        return c == ((frame[0x63 + aux] shl 8) or frame[0x64 + aux])
    }

    private fun upd(c: Int, b0: Int): Int {
        var b = ((b0 shr 1) or ((b0 and 1) shl 7)) and 0xFF
        b = b xor ((b shr 2) and 0xFF)
        val c1 = c and 0xFF
        val t6 = (c and 1) xor ((c shr 2) and 1) xor ((c shr 4) and 1)
        val t7 = ((c shr 1) and 1) xor ((c shr 3) and 1) xor ((c shr 5) and 1)
        val t = (c and 0x3F) or (t6 shl 6) or (t7 shl 7)
        var s = (c shr 7) and 0xFF
        s = s xor ((s shr 2) and 0xFF)
        val c0 = (b xor t xor s) and 0xFF
        return ((c1 shl 8) or c0) and 0xFFFF
    }

    private fun i32(o: Int) = (frame[o] shl 24) or (frame[o + 1] shl 16) or (frame[o + 2] shl 8) or frame[o + 3]
    private fun s16(o: Int) = ((frame[o] shl 8) or frame[o + 1]).toShort().toInt()

    private fun parse(size: Int) {
        val aux = size - 101
        val ok = checkOk(aux)
        val type = frame[1]
        val lat: Double; val lon: Double; val alt: Double; val sp: Double
        when (type) {
            0x9F, 0x8F -> {
                lat = i32(0x0E) / (4294967296.0 / 360.0); lon = i32(0x12) / (4294967296.0 / 360.0); alt = i32(0x16) / 1000.0
                sp = Math.hypot(s16(0x04) / 200.0, s16(0x06) / 200.0)
            }
            0xAF -> {
                lat = i32(0x04) / 1e6; lon = i32(0x08) / 1e6
                var a = (frame[0x0C] shl 16) or (frame[0x0D] shl 8) or frame[0x0E]
                if (a and 0x800000 != 0) a -= 0x1000000
                alt = a / 100.0
                sp = Math.hypot(s16(0x0F) / 100.0, s16(0x11) / 100.0)
            }
            else -> return
        }
        if (!(ok || plausible(lat, lon, alt))) return
        if (!plausible(lat, lon, alt)) return
        val sn = String.format("M10-%X%02d%X%d%04d", (frame[0x5F] shr 4) and 0xF, frame[0x5F] and 0xF, frame[0x5D] and 0xF,
            (((frame[0x60] or (frame[0x61] shl 8)) shr 13) and 7), (frame[0x60] or (frame[0x61] shl 8)) and 0x1FFF)
        frames++
        onFix(SondeFix(sn, frame[0x62], lat, lon, alt, sp, frame[0x1E], System.currentTimeMillis()))
    }
}

/**
 * Vaisala RS92 identifier. The RS92 does not transmit a position: it sends raw GPS pseudoranges, and a position needs
 * external satellite ephemeris. So this decodes only what is in the frame: serial, frame number, GPS time of week,
 * number of satellites tracked, with the CRC of the config block. Layout from rs1729/RS rs92mod.c (4800 baud
 * Manchester, 8N1 LSB-first bytes, 240-byte frames, header 2A 2A 2A 2A 2A 10).
 */
class Rs92Decoder : SondeDecoder {
    override var syncs = 0; private set
    override var frames = 0; private set
    override val note = "RS92: identification only (no position without GPS ephemeris)"
    override var info = ""; private set
    private val slicer = PhaseSlicer(5, false) { sym(it) }
    private val head: IntArray
    private var win = IntArray(120)
    private var wn = 0
    private var inv = false
    private var collecting = false
    private val raw = IntArray(4680)
    private var n = 0
    private val frame = IntArray(240)

    init {
        val bits = ArrayList<Int>()
        for (b in intArrayOf(0x2A, 0x2A, 0x2A, 0x2A, 0x2A, 0x10)) {
            bits += 0
            for (k in 0 until 8) bits += (b shr k) and 1
            bits += 1
        }
        val s = ArrayList<Int>()
        for (b in bits) { if (b == 0) { s += 1; s += 0 } else { s += 0; s += 1 } } // 0 -> 10, 1 -> 01
        head = s.toIntArray()
    }

    override fun push(x: Float) = slicer.push(x)

    private fun sym(b: Int) {
        if (!collecting) {
            win[wn % 120] = b; wn++
            if (wn < 120) return
            var d = 0
            for (k in 0 until 120) if (win[(wn + k) % 120] != head[k]) d++
            if (d <= 12 || d >= 108) { inv = d >= 108; collecting = true; n = 0; syncs++ }
            return
        }
        raw[n++] = if (inv) 1 - b else b
        if (n == raw.size) { collecting = false; wn = 0; parse() }
    }

    private fun parse() {
        for (i in 0 until 6) frame[i] = 0
        // bits: second symbol of each pair; 10 bits per byte: start, 8 data (LSB first), stop
        for (by in 0 until 234) {
            var v = 0
            for (k in 0 until 8) v = v or (raw[2 * (by * 10 + 1 + k) + 1] shl k)
            frame[6 + by] = v
        }
        var crc = 0xFFFF
        for (k in 0x08 until 0x28) {
            crc = crc xor (frame[k] shl 8)
            for (j in 0 until 8) crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
        }
        if (crc != (frame[0x28] or (frame[0x29] shl 8))) return
        val id = (0 until 8).map { frame[0x0C + it] }
        if (id.any { it < 0x20 || it > 0x7E }) return
        val fn = frame[0x08] or (frame[0x09] shl 8)
        val tow = (frame[0x48] or (frame[0x49] shl 8) or (frame[0x4A] shl 16) or (frame[0x4B] shl 24)) / 1000.0
        // 12 PRN fields of 5 bits packed in 8 bytes at 0x4E
        var prns = 0L
        for (k in 0 until 8) prns = prns or (frame[0x4E + k].toLong() shl (8 * k))
        var sats = 0
        for (k in 0 until 12) if (((prns shr (5 * k)) and 0x1F) != 0L) sats++
        frames++
        info = "RS92 ${String(CharArray(8) { id[it].toChar() })}  frame $fn  GPS time of week %.0f s  %d satellites".format(tow, sats)
    }
}

/** Runs several sonde decoders on the same audio so the type does not have to be chosen. */
class AutoSondeDecoder(onFix: (SondeFix) -> Unit, rs41: SondeDecoder) : SondeDecoder {
    val parts: List<SondeDecoder> = listOf(rs41, DfmDecoder(onFix), M10Decoder(onFix), Rs92Decoder())
    override fun push(x: Float) { for (p in parts) p.push(x) }
    override val syncs get() = parts.sumOf { it.syncs }
    override val frames get() = parts.sumOf { it.frames }
    override val note get() = "Auto: RS41 / DFM / M10 / RS92 tried in parallel"
    override val info get() = parts.map { it.info }.firstOrNull { it.isNotEmpty() } ?: ""
}
