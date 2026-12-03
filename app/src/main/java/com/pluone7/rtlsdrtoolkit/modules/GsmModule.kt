package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.FcchDetector
import com.pluone7.rtlsdrtoolkit.dsp.Sweeper
import com.pluone7.rtlsdrtoolkit.dsp.Util
import com.pluone7.rtlsdrtoolkit.ui.GeoPlot
import com.pluone7.rtlsdrtoolkit.ui.GeoPoint
import com.pluone7.rtlsdrtoolkit.ui.LinePlot
import java.io.File
import java.util.Locale

/**
 * GSM carrier survey: sweeps the downlink band, lists ARFCN channels with a signal, and confirms broadcast (BCCH)
 * carriers by detecting their FCCH tone. It logs signal levels with GPS for coverage maps and alerts when a carrier
 * appears or disappears. It does NOT decode cell identity (MCC/MNC/LAC/Cell ID) and never touches call or SMS content.
 */
class GsmModule : Module("GSM") {
    override val defaultFreqHz = 947_000_000L
    override val defaultRate = 2_000_000

    data class Cell(val arfcn: Int, val mhz: Double, val db: Float, val hits: Int, val offsetKhz: Double)
    private enum class St { IDLE, SWEEP, DWELL }

    private var is1800 by mutableStateOf(false)
    private var results by mutableStateOf(emptyList<Cell>())
    private var sweepPlot by mutableStateOf(FloatArray(0))
    private var alerts by mutableStateOf(emptyList<String>())
    private var phase by mutableStateOf("idle")
    private var cov by mutableStateOf(emptyList<Triple<Double, Double, Float>>())
    private var known = HashMap<Int, Triple<Long, Long, Float>>() // first, last, max dB
    private var dbSize by mutableIntStateOf(0)

    @Volatile private var st = St.IDLE
    private var sw: Sweeper? = null
    private var hostRef: HostApi? = null
    private val fcch = FcchDetector()
    private var cands = emptyList<Pair<Int, Double>>() // arfcn, hz
    private var candDb = HashMap<Int, Float>()
    private var ci = 0
    private var skip = 0
    private var chunks = 0
    private var found = ArrayList<Cell>()
    private var prevBcch = HashSet<Int>()

    private fun arfcnList(): List<Pair<Int, Double>> =
        if (is1800) (512..885).map { it to (1805.2 + 0.2 * (it - 512)) * 1e6 }
        else ((0..124).map { it to (935.0 + 0.2 * it) * 1e6 } + (975..1023).map { it to (935.0 + 0.2 * (it - 1024)) * 1e6 })

    override fun onSelected(host: HostApi) { hostRef = host; host.postStatus("GSM: sweeps the downlink band and confirms broadcast carriers. India uses GSM900 and GSM1800.") }
    override fun onStart(host: HostApi) { hostRef = host; startSweep() }
    override fun onStop() { st = St.IDLE; sw = null }

    private fun startSweep() {
        val h = hostRef ?: return
        val (a, b) = if (is1800) 1805e6.toLong() to 1880e6.toLong() else 935e6.toLong() to 960e6.toLong()
        h.configure(a + 600_000, 2_000_000)
        var s: Sweeper? = null
        s = Sweeper(h, a, b) { p -> s?.halt(); onSweepDone(p, s!!) }
        sw = s; st = St.SWEEP; phase = "sweeping"
        s.begin()
    }

    private fun onSweepDone(p: FloatArray, s: Sweeper) {
        sweepPlot = p
        val floor = Util.median(p)
        val scored = arfcnList().mapNotNull { (n, hz) ->
            val c = ((hz - s.startHz) / s.binHz).toInt()
            if (c - 36 < 0 || c + 36 >= p.size) return@mapNotNull null
            var m = -200f
            for (k in -36..36) if (p[c + k] > m) m = p[c + k]
            if (m > floor + 10f) Triple(n, hz, m) else null
        }.sortedByDescending { it.third }.take(16)
        cands = scored.map { it.first to it.second }
        candDb = HashMap(scored.associate { it.first to it.third })
        found = ArrayList(); ci = 0
        if (cands.isEmpty()) { finishRound(); return }
        beginDwell()
    }

    private fun beginDwell() {
        hostRef?.device?.setCenterFreq(cands[ci].second.toLong())
        fcch.reset(); skip = 2; chunks = 0; st = St.DWELL; phase = "checking ${ci + 1}/${cands.size}"
    }

    private fun finishDwell() {
        val (n, hz) = cands[ci]
        found += Cell(n, hz / 1e6, candDb[n] ?: -120f, fcch.hits, fcch.offsetHz / 1000.0)
        ci++
        if (ci < cands.size) beginDwell() else finishRound()
    }

    private fun finishRound() {
        val now = System.currentTimeMillis()
        val cells = found.sortedByDescending { it.db }
        results = cells
        val bcch = cells.filter { it.hits >= 2 }
        val cur = bcch.map { it.arfcn }.toHashSet()
        val h = hostRef
        if (prevBcch.isNotEmpty()) {
            for (a in cur - prevBcch) alert("New GSM carrier: ARFCN $a")
            for (a in prevBcch - cur) alert("GSM carrier lost: ARFCN $a")
        }
        prevBcch = cur
        val loc = h?.location()
        for (c in bcch) {
            val k = known[c.arfcn]
            known[c.arfcn] = Triple(k?.first ?: now, now, maxOf(k?.third ?: -200f, c.db))
        }
        dbSize = known.size
        if (loc != null && bcch.isNotEmpty()) cov = cov + Triple(loc.first, loc.second, bcch.maxOf { it.db })
        h?.let { host ->
            runCatching {
                File(host.outDir, "gsm-cells.csv").appendText(cells.joinToString("") {
                    String.format(Locale.US, "%d,%s,%s,%d,%.3f,%.1f,%d,%.1f\n", now, loc?.first ?: "", loc?.second ?: "", it.arfcn, it.mhz, it.db, it.hits, it.offsetKhz)
                })
            }
        }
        if (st != St.IDLE) startSweep()
    }

    private fun alert(msg: String) {
        alerts = (listOf(msg) + alerts).take(30)
        hostRef?.notifyUser("GSM scan", msg)
    }

    override fun onIq(buf: ByteArray, len: Int) {
        when (st) {
            St.SWEEP -> sw?.feed(buf, len)
            St.DWELL -> {
                if (skip > 0) { skip--; return }
                fcch.feed(buf, len); chunks++
                if (chunks >= 26) finishDwell()
            }
            St.IDLE -> {}
        }
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("GSM carrier survey  ($phase)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!is1800, { is1800 = false }, { Text("GSM900") })
            FilterChip(is1800, { is1800 = true }, { Text("GSM1800") })
        }
        Text("Change band, then Stop and Start. Cell identity (MCC/MNC/LAC/Cell ID) is not decoded.", style = MaterialTheme.typography.bodySmall)
        if (sweepPlot.isNotEmpty()) LinePlot(sweepPlot, Util.median(sweepPlot) - 10f, Util.median(sweepPlot) + 50f, 120)
        Text("Carriers with signal", style = MaterialTheme.typography.titleSmall)
        for (c in results.take(20)) Text(
            "ARFCN ${c.arfcn}  %.1f MHz  %.1f dB  %s".format(c.mhz, c.db, if (c.hits >= 2) "BCCH confirmed (${c.hits} FCCH, offset %.1f kHz)".format(c.offsetKhz) else "no FCCH (traffic or other)"),
            style = MaterialTheme.typography.bodySmall)
        Text("Cell database: $dbSize broadcast carriers seen this session (log: gsm-cells.csv)", style = MaterialTheme.typography.bodySmall)
        for ((a, t) in known.entries.sortedByDescending { it.value.third }.take(12)) Text("  ARFCN $a  best ${"%.1f".format(t.third)} dB", style = MaterialTheme.typography.bodySmall)
        if (alerts.isNotEmpty()) { Text("Alerts", style = MaterialTheme.typography.titleSmall); for (a in alerts.take(8)) Text(a, style = MaterialTheme.typography.bodySmall) }
        Row { Checkbox(false, { host.requestLocationPermission() }); Text("Allow GPS for coverage map", Modifier.padding(top = 12.dp)) }
        if (cov.isNotEmpty()) {
            val lo = cov.minOf { it.third }; val hi = cov.maxOf { it.third }.coerceAtLeast(lo + 1f)
            GeoPlot(cov.map { GeoPoint(it.first, it.second, (it.third - lo) / (hi - lo)) }, 220, true)
            OutlinedButton(onClick = {
                val f = File(host.outDir, "gsm-coverage-${host.stamp()}.kml")
                f.bufferedWriter().use { w ->
                    w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?><kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
                    for ((la, lo2, v) in cov) w.write(String.format(Locale.US, "<Placemark><name>%.1f dB</name><Point><coordinates>%.6f,%.6f</coordinates></Point></Placemark>\n", v, lo2, la))
                    w.write("</Document></kml>")
                }
                host.postStatus("KML saved: ${f.absolutePath}")
            }) { Text("Save coverage KML") }
        }
    }
}

/** OOK/ASK pulse analyser for 433.92 MHz sensors you own (weather stations, remotes). Shows timing and a bit guess; no protocol database. */
class IsmModule : Module("ISM 433") {
    override val defaultFreqHz = 433_920_000L
    override val defaultRate = 250_000
    data class Burst(val time: Long, val pulses: Int, val durMs: Double, val bits: String, val shortUs: Int, val longUs: Int)
    private var bursts by mutableStateOf(emptyList<Burst>())
    private var noise = 0.02f
    private var on = false
    private var run = 0
    private var avg = 0f
    private val ons = ArrayList<Int>()
    private val offs = ArrayList<Int>()

    override fun onSelected(host: HostApi) { host.configure(433_920_000L, 250_000); host.postStatus("ISM: only analyse devices you own. Many sensors are FSK, which this OOK view does not show.") }
    override fun onStart(host: HostApi) { host.configure(433_920_000L, 250_000) }

    override fun onIq(buf: ByteArray, len: Int) {
        val n = len / 2
        for (k in 0 until n) {
            val i = ((buf[2 * k].toInt() and 0xFF) - 127.5f) / 127.5f
            val q = ((buf[2 * k + 1].toInt() and 0xFF) - 127.5f) / 127.5f
            val m = Math.sqrt((i * i + q * q).toDouble()).toFloat()
            avg += 0.25f * (m - avg)
            val thr = maxOf(noise * 3f, noise + 0.04f)
            val now = avg > thr
            if (!now) noise += 0.0005f * (avg - noise)
            if (now == on) { run++; if (!on && run > 1000) endBurst() ; continue } // gap > 4 ms
            if (on) ons += run else offs += run
            on = now; run = 1
        }
    }

    private fun endBurst() {
        if (ons.size >= 8) {
            val sorted = ons.sorted()
            val shortW = sorted.first() * 4; val longW = sorted.last() * 4
            val mid = (sorted.first() + sorted.last()) / 2.0
            val pwm = sorted.last() > sorted.first() * 1.6
            val bits = if (pwm) ons.joinToString("") { if (it > mid) "1" else "0" } else ""
            val dur = (ons.sum() + offs.sum()) * 4 / 1000.0
            bursts = (listOf(Burst(System.currentTimeMillis(), ons.size, dur, bits.take(64), shortW, longW)) + bursts).take(25)
        }
        ons.clear(); offs.clear(); run = 0; on = false
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("OOK bursts: ${bursts.size}", style = MaterialTheme.typography.titleMedium)
        for (b in bursts) Text("${b.pulses} pulses, ${"%.1f".format(b.durMs)} ms, widths ${b.shortUs}/${b.longUs} µs\n${if (b.bits.isEmpty()) "(constant width)" else b.bits}", style = MaterialTheme.typography.bodySmall)
        Text("Press a remote or wait for your weather station. Bits shown assume short pulse = 0, long pulse = 1.", style = MaterialTheme.typography.bodySmall)
    }
}
