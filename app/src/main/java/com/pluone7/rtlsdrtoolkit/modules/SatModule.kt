package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.*

/**
 * Satellites and digital broadcast helpers that stay within what a phone can do honestly:
 *  - Amateur satellites: 1200 baud AX.25 packets (ISS/APRS satellites, telemetry beacons) with manual Doppler offset.
 *  - Meteor-M LRPT: signal check and raw IQ recording for desktop decoding (full LRPT image decode is not done here).
 *  - DAB: detects the ensemble's 96 ms frame structure (null symbols) to confirm a multiplex is present; no audio decode.
 */
class SatModule : Module("Sat/DAB") {
    override val defaultFreqHz = 145_825_000L
    override val defaultRate = 1_200_000
    private enum class Mode { AX25, LRPT, DAB }
    private var mode by mutableStateOf(Mode.AX25)
    private var freq by mutableStateOf("145.825")
    private var doppler by mutableFloatStateOf(0f)
    private var frames by mutableStateOf(emptyList<String>())
    private var total by mutableIntStateOf(0)
    private var level by mutableFloatStateOf(-100f)
    private var dabInfo by mutableStateOf("No data yet")
    @Volatile private var rx: Receiver? = null
    private var hostRef: HostApi? = null
    private val lock = AutoLock()

    // DAB null-symbol detector (2.048 Msps, 256-sample blocks = 0.125 ms)
    private val blk = 256
    private var blkAcc = 0.0; private var blkN = 0
    private val hist = DoubleArray(768) // one 96 ms frame of blocks
    private var hp = 0; private var hCount = 0L
    private var lastNull = -1000000L
    private val intervals = ArrayList<Double>()
    private var nullHits = 0

    private fun tune() {
        val h = hostRef ?: return
        val f = (freq.toDoubleOrNull() ?: return) * 1e6
        when (mode) {
            Mode.AX25 -> {
                h.configure((f - 100_000).toLong(), 1_200_000)
                val afsk = Afsk1200()
                val hdlc = HdlcDecoder { bytes, _ ->
                    Ax25.parse(bytes, System.currentTimeMillis())?.let { p -> total++; frames = (listOf("${p.src}>${p.path}  ${p.info.take(80)}") + frames).take(60) }
                }
                val slicer = BitSlicer(40.0, hdlc, false)
                rx = Receiver(Demod.NFM, 1_200_000, -100_000.0 + doppler) { a, n -> for (i in 0 until n) slicer.push(afsk.demod(a[i])) }
            }
            Mode.LRPT -> { h.configure(f.toLong(), 1_200_000); rx = null }
            Mode.DAB -> { h.configure(f.toLong(), 2_048_000); rx = null; nullHits = 0; intervals.clear(); hCount = 0; hp = 0; lastNull = -1000000L; dabInfo = "Listening..." }
        }
    }

    override fun onSelected(host: HostApi) { hostRef = host; tune() }
    override fun onStart(host: HostApi) { hostRef = host; tune() }
    override fun onStop() { rx = null }
    override fun onTapFreq(hz: Long, host: HostApi): Boolean { freq = "%.4f".format(hz / 1e6); tune(); return true }

    override fun onIq(buf: ByteArray, len: Int) {
        if (lock.active) { lock.feed(buf, len); return }
        when (mode) {
            Mode.AX25 -> rx?.let { it.process(buf, len); level = it.rfDb.toFloat() }
            Mode.LRPT -> {
                var s = 0.0; val n = len / 2
                for (k in 0 until n) { val i = ((buf[2 * k].toInt() and 0xFF) - 127.5) / 127.5; val q = ((buf[2 * k + 1].toInt() and 0xFF) - 127.5) / 127.5; s += i * i + q * q }
                level = (10 * Math.log10(s / n + 1e-12)).toFloat()
            }
            Mode.DAB -> dab(buf, len)
        }
    }

    private fun dab(buf: ByteArray, len: Int) {
        val n = len / 2
        for (k in 0 until n) {
            val i = ((buf[2 * k].toInt() and 0xFF) - 127.5) / 127.5; val q = ((buf[2 * k + 1].toInt() and 0xFF) - 127.5) / 127.5
            blkAcc += i * i + q * q
            if (++blkN == blk) {
                hist[hp] = blkAcc / blk; hp = (hp + 1) % hist.size; hCount++
                blkAcc = 0.0; blkN = 0
                if (hCount >= hist.size) checkNull()
            }
        }
    }

    private fun checkNull() {
        // average of the last 8 blocks (1 ms) versus the median of the frame
        var recent = 0.0
        for (j in 1..8) recent += hist[(hp - j + hist.size) % hist.size]
        recent /= 8
        val sorted = hist.sorted(); val med = sorted[sorted.size / 2]
        level = (10 * Math.log10(med + 1e-12)).toFloat()
        if (recent < 0.3 * med && hCount - lastNull > 300) {
            if (lastNull > 0) {
                val ms = (hCount - lastNull) * blk / 2048.0
                intervals += ms; if (intervals.size > 8) intervals.removeAt(0)
                if (Math.abs(ms - 96.0) < 2.0) nullHits++
            }
            lastNull = hCount
            dabInfo = if (nullHits >= 3) "DAB ensemble present: $nullHits null symbols at the 96 ms frame period (transmission mode I)" else "Possible DAB: ${intervals.takeLast(3).joinToString { "%.1f ms".format(it) }}"
        }
    }

    @Composable
    override fun Content(host: HostApi) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(mode == Mode.AX25, { mode = Mode.AX25; freq = "145.825"; tune() }, { Text("Amateur sat AX.25") })
            FilterChip(mode == Mode.LRPT, { mode = Mode.LRPT; freq = "137.900"; tune() }, { Text("Meteor LRPT") })
            FilterChip(mode == Mode.DAB, { mode = Mode.DAB; freq = "174.928"; tune() }, { Text("DAB check") })
        }
        AutoLockRow(host, lock, when (mode) { Mode.AX25 -> "145.6-146.0"; Mode.LRPT -> "137-138"; Mode.DAB -> "174-240" }) { l ->
            l.firstOrNull()?.let { mhz ->
                freq = if (mode == Mode.DAB) ScannerModule.DAB.minByOrNull { Math.abs(it.second - mhz) }!!.second.toString() else "%.4f".format(mhz)
            }
            tune()
        }
        when (mode) {
            Mode.AX25 -> FreqSlider(freq, 144.0, 148.0, 0.0025, { freq = it }, { tune() })
            Mode.LRPT -> FreqSlider(freq, 137.0, 138.0, 0.0025, { freq = it }, { tune() })
            Mode.DAB -> FreqSlider(freq, 174.0, 240.0, 0.016, { freq = it }, { tune() })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text(Info.sat(mode.name), style = MaterialTheme.typography.bodySmall)
        Text("Signal ${"%.0f".format(level)} dBFS", style = MaterialTheme.typography.bodySmall)
        when (mode) {
            Mode.AX25 -> {
                Text("AX.25 packets: $total", style = MaterialTheme.typography.titleMedium)
                Text("Doppler offset ${"%.1f".format(doppler / 1000)} kHz (use about +3 kHz as a satellite approaches, -3 kHz as it leaves)", style = MaterialTheme.typography.bodySmall)
                Slider(doppler, { doppler = it }, valueRange = -4000f..4000f, onValueChangeFinished = { tune() })
                Text("Try 145.825 MHz (ISS/APRS satellites) during a pass; use a pass predictor app for times. 9600 baud satellites are not decoded.", style = MaterialTheme.typography.bodySmall)
                for (f in frames.take(30)) Text(f, style = MaterialTheme.typography.bodySmall)
            }
            Mode.LRPT -> {
                Text("Meteor-M LRPT (137.1 / 137.9 MHz)", style = MaterialTheme.typography.titleMedium)
                Text("Images are not decoded in the app. Record the pass as raw IQ and decode it on a computer (for example SatDump).", style = MaterialTheme.typography.bodySmall)
                Text("Use the main Record IQ button while the pass is overhead (1.2 Msps .cu8 file in the app folder).", style = MaterialTheme.typography.bodySmall)
            }
            Mode.DAB -> {
                Text(dabInfo, style = MaterialTheme.typography.titleSmall)
                Text("Checks whether a DAB multiplex is on air (block 5A 174.928, 7D 194.064, 11D 222.064, 12B 225.648 MHz). Audio decoding is not implemented.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
