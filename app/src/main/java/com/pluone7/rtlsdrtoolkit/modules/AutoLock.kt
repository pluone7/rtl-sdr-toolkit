package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.Sweeper

/**
 * Auto scan and lock: sweeps a frequency range, finds the strongest signals and hands them to the module, which then
 * tunes to the best one. Modules route their IQ to [feed] while [active] is true.
 */
class AutoLock {
    var active by mutableStateOf(false); private set
    var message by mutableStateOf("")
    private var sw: Sweeper? = null
    var progress by mutableFloatStateOf(0f); private set
    var nowMhz by mutableDoubleStateOf(0.0); private set
    private var rA = 0L; private var rB = 0L; private var rPass = 0; private var rPasses = 3
    private var bestText = ""

    fun start(host: HostApi, startMhz: Double, stopMhz: Double, count: Int, onDone: (List<Double>) -> Unit) {
        if (!host.running) { message = "Press Start first"; return }
        if (stopMhz <= startMhz) { message = "Bad range"; return }
        val a = (startMhz * 1e6).toLong(); val b = (stopMhz * 1e6).toLong()
        val binHz = 2_000_000 / 1024.0
        val n = ((b - a) / binHz).toInt() + 1
        val hold = FloatArray(n) { -200f }
        val passes = 3
        var pass = 0
        rA = a; rB = b; rPasses = passes; rPass = 0; progress = 0f; bestText = ""
        host.configure(a + 600_000, 2_000_000)
        active = true
        fun runPass() {
            rPass = pass
            message = "Auto scan %.1f-%.1f MHz, pass %d/%d...%s".format(startMhz, stopMhz, pass + 1, passes, bestText)
            var s: Sweeper? = null
            s = Sweeper(host, a, b) { p ->
                s?.halt()
                for (i in 0 until minOf(n, p.size)) if (p[i] > hold[i]) hold[i] = p[i]
                pass++
                if (pass < passes) {
                    var bi = 0
                    val tmp = hold.copyOf(); smoothSpikes(tmp, a)
                    for (i in tmp.indices) if (tmp[i] > tmp[bi]) bi = i
                    bestText = "  strongest so far %.3f MHz".format((a + bi * binHz) / 1e6)
                }
                if (pass < passes) runPass() else finish(hold, a, binHz, count, onDone)
            }
            sw = s
            s.begin()
        }
        runPass()
    }

    private fun smoothSpikes(hold: FloatArray, a: Long) {
        val n = hold.size; val binHz = 2_000_000 / 1024.0
        var c = a + 600_000L
        while (c < a + n * binHz + 600_000) {
            val ci = ((c - a) / binHz).toInt()
            val l = ci - 6; val r = ci + 6
            if (l >= 0 && r < n) for (i in ci - 5..ci + 5) hold[i] = hold[l] + (hold[r] - hold[l]) * (i - l) / (r - l).toFloat()
            c += 1_200_000L
        }
    }

    private fun finish(hold: FloatArray, a: Long, binHz: Double, count: Int, onDone: (List<Double>) -> Unit) {
        val n = hold.size
        // The RTL-SDR has a DC spike at the centre of every 1.2 MHz step: replace those bins by interpolation.
        smoothSpikes(hold, a)
        val sorted = hold.sortedArray(); val med = sorted[n / 2]
        val cand = ArrayList<Pair<Int, Float>>()
        for (i in 4 until n - 4) {
            val v = hold[i]
            if (v < med + 10f) continue
            var mx = true
            for (k in -4..4) if (hold[i + k] > v) { mx = false; break }
            if (mx) cand += i to v
        }
        val found = ArrayList<Double>()
        for ((i, v) in cand.sortedByDescending { it.second }) {
            // centre of the contiguous region within 6 dB of the peak (gives the middle of a wide FM station)
            var l = i; var r = i
            while (l > 0 && i - l < 60 && hold[l - 1] > v - 6f) l--
            while (r < n - 1 && r - i < 60 && hold[r + 1] > v - 6f) r++
            val hz = a + (l + r) / 2.0 * binHz
            if (found.none { Math.abs(it - hz) < 25_000.0 }) found += hz
            if (found.size >= count) break
        }
        active = false; sw = null
        message = if (found.isEmpty()) "No signal found in range" else "Locked %.4f MHz (%.0f dB over noise)".format(found[0] / 1e6, (cand.maxOfOrNull { it.second } ?: med) - med)
        onDone(found.map { it / 1e6 })
    }

    fun feed(buf: ByteArray, len: Int) {
        val s = sw ?: return
        s.feed(buf, len)
        if (active) {
            val f = s.progress
            nowMhz = (rA + f * (rB - rA)) / 1e6
            progress = ((rPass + f) / rPasses).coerceIn(0f, 1f)
        }
    }
    fun cancel() { sw?.halt(); sw = null; active = false }
}

/** Range field and Auto-lock button. [onLocked] receives the strongest signals (MHz) and should tune to the first. */
@Composable
fun AutoLockRow(host: HostApi, lock: AutoLock, defaultRange: String, count: Int = 1, onLocked: (List<Double>) -> Unit) {
    var range by remember(defaultRange) { mutableStateOf(defaultRange) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        OutlinedTextField(range, { range = it }, label = { Text("Auto-lock range MHz") }, singleLine = true, modifier = Modifier.weight(1f))
        Button(onClick = {
            val p = range.split("-").mapNotNull { it.trim().toDoubleOrNull() }
            if (p.size == 2) lock.start(host, p[0], p[1], count, onLocked) else lock.message = "Use the form 88-108"
        }, enabled = !lock.active) { Text(if (lock.active) "Scanning" else "Auto-lock") }
    }
    if (lock.active) {
        Text("Scanning now: %.3f MHz".format(lock.nowMhz), style = MaterialTheme.typography.titleSmall)
        LinearProgressIndicator(progress = { lock.progress }, modifier = Modifier.fillMaxWidth())
    }
    if (lock.message.isNotEmpty()) Text(lock.message, style = MaterialTheme.typography.bodySmall)
}

/** Frequency slider: drag to change [mhz] (shown live), retunes when released. */
@Composable
fun FreqSlider(mhz: String, min: Double, max: Double, step: Double, onChange: (String) -> Unit, onDone: () -> Unit) {
    val v = (mhz.toDoubleOrNull() ?: min).coerceIn(min, max)
    Text("%.4f MHz   (%.3f - %.3f)".format(v, min, max), style = MaterialTheme.typography.bodySmall)
    Slider(
        value = v.toFloat(),
        onValueChange = { x -> onChange("%.4f".format(Math.round(x / step) * step)) },
        valueRange = min.toFloat()..max.toFloat(),
        onValueChangeFinished = onDone,
    )
}
