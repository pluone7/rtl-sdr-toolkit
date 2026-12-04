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

    fun start(host: HostApi, startMhz: Double, stopMhz: Double, count: Int, onDone: (List<Double>) -> Unit) {
        if (!host.running) { message = "Press Start first"; return }
        if (stopMhz <= startMhz) { message = "Bad range"; return }
        val a = (startMhz * 1e6).toLong(); val b = (stopMhz * 1e6).toLong()
        host.configure(a + 600_000, 2_000_000)
        message = "Auto scan %.1f-%.1f MHz...".format(startMhz, stopMhz)
        var s: Sweeper? = null
        s = Sweeper(host, a, b) { p ->
            s?.halt()
            val found = ArrayList<Double>()
            for ((hz, _) in s!!.peaks(p, 10f, 60)) {
                if (found.none { Math.abs(it - hz) < 12_500.0 }) found += hz
                if (found.size >= count) break
            }
            active = false; sw = null
            message = if (found.isEmpty()) "No signal found in range" else "Locked %.4f MHz".format(found[0] / 1e6)
            onDone(found.map { it / 1e6 })
        }
        sw = s; active = true
        s.begin()
    }

    fun feed(buf: ByteArray, len: Int) { sw?.feed(buf, len) }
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
    if (lock.message.isNotEmpty()) Text(lock.message, style = MaterialTheme.typography.bodySmall)
}
