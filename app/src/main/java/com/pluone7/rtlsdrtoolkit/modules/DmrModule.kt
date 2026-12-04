package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.*

/** DMR burst detector: shows that a DMR channel is active, base/mobile, voice/data, colour code. No voice, no IDs. */
class DmrModule : Module("DMR") {
    override val defaultFreqHz = 438_000_000L
    override val defaultRate = 1_200_000
    private var freq by mutableStateOf("438.000")
    private var log by mutableStateOf(emptyList<String>())
    private var count by mutableIntStateOf(0)
    private var level by mutableFloatStateOf(-100f)
    @Volatile private var rx: Receiver? = null
    private var hostRef: HostApi? = null
    private val lock = AutoLock()

    private fun tune() {
        val h = hostRef ?: return
        val f = (freq.toDoubleOrNull() ?: return) * 1e6
        h.configure((f - 100_000).toLong(), 1_200_000)
        val det = DmrDetector { b ->
            count++
            log = (listOf("${b.kind}${if (b.colorCode >= 0) "  CC ${b.colorCode}  ${b.dataType}" else if (b.dataType.isNotEmpty()) "  ${b.dataType}" else ""}") + log).take(40)
        }
        rx = Receiver(Demod.DATA, 1_200_000, -100_000.0) { a, n -> for (i in 0 until n) det.push(a[i]) }
    }
    override fun onSelected(host: HostApi) { hostRef = host; tune(); host.postStatus("DMR: detection only. Voice is encoded with a proprietary vocoder and is not decoded.") }
    override fun onStart(host: HostApi) { hostRef = host; tune() }
    override fun onStop() { rx = null }
    override fun onTapFreq(hz: Long, host: HostApi): Boolean { freq = "%.4f".format(Math.round(hz / 12_500.0) * 0.0125); tune(); return true }
    override fun onIq(buf: ByteArray, len: Int) { if (lock.active) { lock.feed(buf, len); return }; rx?.let { it.process(buf, len); level = it.rfDb.toFloat() } }

    @Composable
    override fun Content(host: HostApi) {
        AutoLockRow(host, lock, "430-440") { l -> l.firstOrNull()?.let { freq = "%.4f".format(it) }; tune() }
        FreqSlider(freq, 420.0, 450.0, 0.0125, { freq = it }, { tune() })
        Text("DMR bursts detected: $count", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz (12.5 kHz channel)") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text("Signal ${"%.0f".format(level)} dBFS. Find an active DMR channel with the Scanner first (VHF/UHF commercial or amateur bands). Colour code and data type come from the slot-type field and are experimental.", style = MaterialTheme.typography.bodySmall)
        for (l in log.take(30)) Text(l, style = MaterialTheme.typography.bodySmall)
    }
}
