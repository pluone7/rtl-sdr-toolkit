package com.pluone7.rtlsdrtoolkit.adsb

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * Mode S / ADS-B (1090 MHz) decoder. Expects unsigned 8-bit IQ sampled at 2 Msps.
 * Only DF17/DF18 extended squitters with a valid CRC-24 are accepted (no error correction).
 */
class AdsbDecoder(private val nowMs: () -> Long = { System.currentTimeMillis() }) {
    val aircraft = HashMap<Int, Aircraft>()
    var messageCount = 0L; private set

    private var mag = ShortArray(0)
    private var tail = ShortArray(0)

    /** Feed one chunk of raw IQ bytes. */
    @Synchronized
    fun process(iq: ByteArray, len: Int) {
        val n = len / 2
        val need = tail.size + n
        if (mag.size < need) mag = ShortArray(need)
        System.arraycopy(tail, 0, mag, 0, tail.size)
        var o = tail.size
        for (k in 0 until n) {
            val i = (iq[2 * k].toInt() and 0xFF) - 128
            val q = (iq[2 * k + 1].toInt() and 0xFF) - 128
            mag[o++] = hypot(i.toFloat(), q.toFloat()).toInt().toShort()
        }
        val total = o
        val span = 16 + 224
        var p = 0
        val msg = ByteArray(14)
        while (p + span < total) {
            if (preamble(p)) {
                val got = demod(p + 16, msg)
                if (got) { handle(msg.copyOf()); p += span; continue }
            }
            p++
        }
        val keep = minOf(span, total - p).coerceAtLeast(0)
        tail = mag.copyOfRange(total - keep, total)
    }

    private fun preamble(p: Int): Boolean {
        val m = mag
        val hi = intArrayOf(m[p].toInt(), m[p + 2].toInt(), m[p + 7].toInt(), m[p + 9].toInt())
        val lo = intArrayOf(m[p + 1].toInt(), m[p + 3].toInt(), m[p + 4].toInt(), m[p + 5].toInt(),
            m[p + 6].toInt(), m[p + 8].toInt())
        val minHi = hi.min(); val maxLo = lo.max()
        return minHi > 12 && minHi > maxLo + maxLo / 2
    }

    private fun demod(start: Int, out: ByteArray): Boolean {
        out.fill(0)
        for (bit in 0 until 112) {
            val a = mag[start + 2 * bit]; val b = mag[start + 2 * bit + 1]
            if (a > b) out[bit shr 3] = (out[bit shr 3].toInt() or (0x80 shr (bit and 7))).toByte()
            if (bit == 4) {
                val df = (out[0].toInt() and 0xFF) shr 3
                if (df != 17 && df != 18) return false
            }
        }
        return crc(out) == 0
    }

    private fun handle(b: ByteArray) {
        val icao = ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val now = nowMs()
        messageCount++
        val ac = aircraft.getOrPut(icao) { Aircraft(icao) }
        ac.messages++; ac.lastSeenMs = now
        decodeMe(ac, b, now)
    }

    internal fun decodeMe(ac: Aircraft, b: ByteArray, now: Long) {
        fun u(i: Int) = b[i].toInt() and 0xFF
        val tc = u(4) shr 3
        when (tc) {
            in 1..4 -> {
                val cs = StringBuilder()
                var bits = 0L
                for (i in 5..10) bits = (bits shl 8) or u(i).toLong()
                for (c in 0 until 8) cs.append(CHARSET[((bits shr (42 - 6 * c)) and 0x3F).toInt()])
                ac.callsign = cs.toString().trim().replace('#', ' ').trim()
            }
            in 9..18 -> {
                val v = (u(5) shl 4) or (u(6) shr 4)
                if (v and 0x10 != 0) {
                    val n = ((v and 0xFE0) shr 1) or (v and 0xF)
                    ac.altitudeFt = n * 25 - 1000
                }
                val f = (u(6) shr 2) and 1
                val lat = ((u(6) and 3) shl 15) or (u(7) shl 7) or (u(8) shr 1)
                val lon = ((u(8) and 1) shl 16) or (u(9) shl 8) or u(10)
                if (f == 0) { ac.evenLat = lat; ac.evenLon = lon; ac.evenTime = now }
                else { ac.oddLat = lat; ac.oddLon = lon; ac.oddTime = now }
                if (ac.evenTime > 0 && ac.oddTime > 0 && kotlin.math.abs(ac.evenTime - ac.oddTime) < 10_000) {
                    cprGlobal(ac, newestIsOdd = ac.oddTime >= ac.evenTime)
                }
            }
            19 -> if ((u(4) and 7) == 1 || (u(4) and 7) == 2) {
                val mult = if ((u(4) and 7) == 2) 4 else 1
                val ew = (((u(5) and 3) shl 8) or u(6)) - 1
                val ns = (((u(7) and 0x7F) shl 3) or (u(8) shr 5)) - 1
                if (ew >= 0 && ns >= 0) {
                    val vew = (if (u(5) and 4 != 0) -ew else ew) * mult
                    val vns = (if (u(7) and 0x80 != 0) -ns else ns) * mult
                    ac.speedKt = hypot(vew.toDouble(), vns.toDouble())
                    var h = Math.toDegrees(atan2(vew.toDouble(), vns.toDouble()))
                    if (h < 0) h += 360.0
                    ac.headingDeg = h
                }
                val vr = (((u(8) and 7) shl 6) or (u(9) shr 2)) - 1
                if (vr >= 0) ac.vRateFpm = (if (u(8) and 8 != 0) -vr else vr) * 64
            }
        }
    }

    private fun cprGlobal(ac: Aircraft, newestIsOdd: Boolean) {
        val lat0 = ac.evenLat.toDouble(); val lat1 = ac.oddLat.toDouble()
        val j = floor((59 * lat0 - 60 * lat1) / 131072.0 + 0.5)
        var rl0 = 6.0 * (mod(j, 60.0) + lat0 / 131072.0)
        var rl1 = (360.0 / 59) * (mod(j, 59.0) + lat1 / 131072.0)
        if (rl0 >= 270) rl0 -= 360
        if (rl1 >= 270) rl1 -= 360
        if (nl(rl0) != nl(rl1)) return
        val lat = if (newestIsOdd) rl1 else rl0
        val nlv = nl(lat)
        val ni = max(nlv - (if (newestIsOdd) 1 else 0), 1)
        val dlon = 360.0 / ni
        val m = floor((ac.evenLon * (nlv - 1) - ac.oddLon.toDouble() * nlv) / 131072.0 + 0.5)
        var lon = dlon * (mod(m, ni.toDouble()) + (if (newestIsOdd) ac.oddLon else ac.evenLon) / 131072.0)
        if (lon >= 180) lon -= 360
        if (lat in -90.0..90.0) { ac.lat = lat; ac.lon = lon }
    }

    /** Drop aircraft not heard for [maxAgeMs]. */
    @Synchronized
    fun prune(maxAgeMs: Long = 60_000) {
        val t = nowMs()
        aircraft.values.removeAll { t - it.lastSeenMs > maxAgeMs }
    }

    @Synchronized
    fun snapshot(): List<Aircraft> = aircraft.values.map { it.copy() }.sortedByDescending { it.lastSeenMs }

    companion object {
        private const val CHARSET = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ#####_###############0123456789######"

        private fun mod(a: Double, b: Double) = a - b * floor(a / b)

        internal fun nl(latIn: Double): Int {
            val lat = kotlin.math.abs(latIn)
            if (lat == 0.0) return 59
            if (lat == 87.0) return 2
            if (lat > 87.0) return 1
            return floor(2 * PI / acos(1 - (1 - cos(PI / 30)) / (cos(PI / 180 * lat) * cos(PI / 180 * lat)))).toInt()
        }

        /** CRC-24 check over a 112-bit message; returns 0 when valid. */
        fun crc(b: ByteArray): Int {
            var reg = 0
            for (i in 0 until 88) {
                val bit = ((b[i shr 3].toInt() and 0xFF) shr (7 - (i and 7))) and 1
                val top = ((reg shr 23) and 1) xor bit
                reg = (reg shl 1) and 0xFFFFFF
                if (top != 0) reg = reg xor 0xFFF409
            }
            val parity = ((b[11].toInt() and 0xFF) shl 16) or ((b[12].toInt() and 0xFF) shl 8) or (b[13].toInt() and 0xFF)
            return reg xor parity
        }

        fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        /** Known public test messages; returns a human-readable pass/fail report. */
        fun selfTest(): String {
            val d = AdsbDecoder { 1_000L }
            val msgs = listOf(
                "8D4840D6202CC371C32CE0576098", "8D40621D58C382D690C8AC2863A7",
                "8D40621D58C386435CC412692AD6", "8D485020994409940838175B284F",
            )
            val sb = StringBuilder()
            var allOk = true
            for (m in msgs) {
                val b = hex(m)
                val ok = crc(b) == 0
                allOk = allOk && ok
                d.messageCount++
                val icao = ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
                d.decodeMe(d.aircraft.getOrPut(icao) { Aircraft(icao) }, b, 1_000L)
            }
            for (a in d.aircraft.values) sb.append(
                "${a.icaoHex} ${a.callsign} alt=${a.altitudeFt} spd=${a.speedKt?.toInt()} hdg=${a.headingDeg?.let { "%.1f".format(it) }} pos=${a.lat?.let { "%.4f".format(it) }},${a.lon?.let { "%.4f".format(it) }}\n")
            sb.append(if (allOk) "CRC OK on all test messages" else "CRC FAILED")
            return sb.toString()
        }
    }
}
