package com.pluone7.rtlsdrtoolkit.dsp

import kotlin.math.floor

data class AprsPacket(
    val time: Long, val src: String, val path: String, val info: String,
    val lat: Double? = null, val lon: Double? = null, val speedKt: Int? = null, val course: Int? = null,
) { val raw: String get() = "$src>$path:$info" }

object Ax25 {
    fun parse(f: ByteArray, nowMs: Long): AprsPacket? {
        val len = f.size - 2 // strip CRC
        if (len < 16) return null
        val calls = ArrayList<String>()
        var i = 0
        while (i + 7 <= len) {
            val sb = StringBuilder()
            for (k in 0 until 6) { val ch = ((f[i + k].toInt() and 0xFF) shr 1).toChar(); if (ch != ' ') sb.append(ch) }
            val ssid = ((f[i + 6].toInt() shr 1) and 0xF)
            calls += if (ssid != 0) "$sb-$ssid" else sb.toString()
            val last = (f[i + 6].toInt() and 1) == 1
            i += 7
            if (last) break
        }
        if (calls.size < 2 || i + 2 > len) return null
        i += 2 // control, pid
        val info = String(f, i, len - i, Charsets.ISO_8859_1)
        val dest = calls[0]; val src = calls[1]
        val path = (listOf(dest) + calls.drop(2)).joinToString(",")
        val pos = parsePosition(info, dest)
        return AprsPacket(nowMs, src, path, info.replace(Regex("[\\r\\n]"), " "), pos?.lat, pos?.lon, pos?.speed, pos?.course)
    }

    data class Pos(val lat: Double, val lon: Double, val speed: Int? = null, val course: Int? = null)

    private fun parsePosition(info: String, dest: String): Pos? {
        if (info.isEmpty()) return null
        return try {
            when (info[0]) {
                '!', '=' -> plain(info, 1)
                '/', '@' -> plain(info, 8)
                '`', '\'' -> micE(info, dest)
                else -> null
            }
        } catch (e: Exception) { null }
    }

    private fun plain(s: String, o: Int): Pos? {
        if (s.length < o + 8) return null
        if (s[o].isDigit()) { // uncompressed DDMM.mmN/DDDMM.mmE
            if (s.length < o + 19) return null
            val lat = s.substring(o, o + 2).toDouble() + s.substring(o + 2, o + 7).toDouble() / 60.0
            val lon = s.substring(o + 9, o + 12).toDouble() + s.substring(o + 12, o + 17).toDouble() / 60.0
            return Pos(if (s[o + 7] == 'S') -lat else lat, if (s[o + 17] == 'W') -lon else lon)
        }
        // compressed: table, 4+4 base-91 chars, symbol
        fun b91(a: Int) = (0 until 4).fold(0L) { acc, k -> acc * 91 + (s[a + k].code - 33) }
        val lat = 90 - b91(o + 1) / 380926.0
        val lon = -180 + b91(o + 5) / 190463.0
        return Pos(lat, lon)
    }

    private fun micE(info: String, dest: String): Pos? {
        if (dest.length < 6 || info.length < 9) return null
        fun dig(c: Char): Int = when (c) { in '0'..'9' -> c - '0'; in 'A'..'J' -> c - 'A'; in 'P'..'Y' -> c - 'P'; else -> 0 }
        val d = dest.take(6).map { dig(it) }
        var lat = d[0] * 10 + d[1] + (d[2] * 10 + d[3] + (d[4] * 10 + d[5]) / 100.0) / 60.0
        if (dest[3] < 'P') lat = -lat
        var lonDeg = info[1].code - 28
        if (dest[4] >= 'P') lonDeg += 100
        if (lonDeg >= 190) lonDeg -= 190 else if (lonDeg >= 180) lonDeg -= 80
        var m = info[2].code - 28
        if (m >= 60) m -= 60
        var lon = lonDeg + (m + (info[3].code - 28) / 100.0) / 60.0
        if (dest[5] >= 'P') lon = -lon
        var sp = (info[4].code - 28) * 10 + (info[5].code - 28) / 10
        var co = ((info[5].code - 28) % 10) * 100 + (info[6].code - 28)
        if (sp >= 800) sp -= 800
        if (co >= 400) co -= 400
        return Pos(lat, lon, sp, co)
    }
}

data class Vessel(
    val mmsi: Long, var name: String = "", var lat: Double? = null, var lon: Double? = null,
    var sogKt: Double? = null, var cog: Double? = null, var type: Int = 0, var last: Long = 0, var count: Int = 0,
)

/** AIS (VDL) message decoder over the HDLC bit stream. */
object Ais {
    private fun bits(f: ByteArray, s: Int, n: Int): Long {
        var v = 0L
        for (i in s until s + n) v = (v shl 1) or ((f[i shr 3].toInt() shr (i and 7)) and 1).toLong()
        return v
    }
    private fun sbits(f: ByteArray, s: Int, n: Int): Long { val v = bits(f, s, n); return if (v shr (n - 1) != 0L) v - (1L shl n) else v }
    private fun text(f: ByteArray, s: Int, chars: Int): String {
        val sb = StringBuilder()
        for (k in 0 until chars) { val v = bits(f, s + 6 * k, 6).toInt(); sb.append(if (v < 32) (v + 64).toChar() else v.toChar()) }
        return sb.toString().replace('@', ' ').trim()
    }

    fun decode(f: ByteArray, dataBits: Int, table: MutableMap<Long, Vessel>, now: Long): Vessel? {
        if (dataBits < 38) return null
        val type = bits(f, 0, 6).toInt()
        val mmsi = bits(f, 8, 30)
        val v = table.getOrPut(mmsi) { Vessel(mmsi) }
        v.last = now; v.count++
        when (type) {
            1, 2, 3 -> if (dataBits >= 137) {
                val sog = bits(f, 50, 10); val lon = sbits(f, 61, 28); val lat = sbits(f, 89, 27); val cog = bits(f, 116, 12)
                if (lon != 108600000L && lat != 54600000L) { v.lon = lon / 600000.0; v.lat = lat / 600000.0 }
                if (sog != 1023L) v.sogKt = sog / 10.0
                if (cog != 3600L) v.cog = cog / 10.0
            }
            18, 19 -> if (dataBits >= 124) {
                val sog = bits(f, 46, 10); val lon = sbits(f, 57, 28); val lat = sbits(f, 85, 27); val cog = bits(f, 112, 12)
                if (lon != 108600000L && lat != 54600000L) { v.lon = lon / 600000.0; v.lat = lat / 600000.0 }
                if (sog != 1023L) v.sogKt = sog / 10.0
                if (cog != 3600L) v.cog = cog / 10.0
            }
            5 -> if (dataBits >= 232) { v.name = text(f, 112, 20); v.type = bits(f, 232, 8).toInt().takeIf { dataBits >= 240 } ?: 0 }
            24 -> if (dataBits >= 160 && bits(f, 38, 2) == 0L) v.name = text(f, 40, 20)
            else -> {}
        }
        return v
    }
}
