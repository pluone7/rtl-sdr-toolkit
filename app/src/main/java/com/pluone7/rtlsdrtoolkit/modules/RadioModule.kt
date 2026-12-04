package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.AudioOut
import com.pluone7.rtlsdrtoolkit.dsp.CwDecoder
import com.pluone7.rtlsdrtoolkit.dsp.Demod
import com.pluone7.rtlsdrtoolkit.dsp.Receiver

/** Listen to FM/AM/SSB/CW: broadcast FM, air band, marine VHF, ham bands, amateur satellites (manual Doppler). */
class RadioModule : Module("Radio") {
    override val defaultFreqHz = 100_000_000L
    override val defaultRate = 1_200_000
    private var mode by mutableStateOf(Demod.WFM)
    private var freqMhz by mutableStateOf("100.000")
    private var squelch by mutableFloatStateOf(-70f)
    private var volume by mutableFloatStateOf(0.8f)
    private var level by mutableFloatStateOf(-100f)
    private var cwText by mutableStateOf("")
    private var lastUi = 0L
    @Volatile private var receiver: Receiver? = null
    private var audio: AudioOut? = null
    private var cw: CwDecoder? = null
    private var hostRef: HostApi? = null
    private val lock = AutoLock()
    private var infoText by mutableStateOf(Info.mode(Demod.WFM))

    private val presets = listOf(
        Triple("FM 100", 100.0, Demod.WFM), Triple("Air 121.5", 121.5, Demod.AM), Triple("Air 123.45", 123.45, Demod.AM),
        Triple("Marine 16", 156.8, Demod.NFM), Triple("2m 145.5", 145.5, Demod.NFM), Triple("ISS 145.8", 145.8, Demod.NFM),
        Triple("70cm 433.5", 433.5, Demod.NFM), Triple("PMR 446", 446.0, Demod.NFM),
    )

    override fun onSelected(host: HostApi) { hostRef = host; tune() }
    override fun onStart(host: HostApi) {
        hostRef = host
        audio = AudioOut().also { it.volume = volume; it.start() }
        tune()
    }
    override fun onStop() { audio?.release(); audio = null }

    private fun tune() {
        val h = hostRef ?: return
        val f = (freqMhz.toDoubleOrNull() ?: return) * 1e6
        // Park the wanted signal 100 kHz off centre to dodge the RTL DC spike, then shift it back digitally.
        h.configure((f - 100_000).toLong(), 1_200_000)
        cw = if (mode == Demod.CW) CwDecoder(700.0) { cwText = (cwText + it).takeLast(300) } else null
        receiver = Receiver(mode, 1_200_000, -100_000.0) { a, n ->
            audio?.write(a, n)
            cw?.process(a, n)
        }.also { it.squelchDb = squelchDb() }
    }

    private fun squelchDb() = if (squelch <= -69f) -200.0 else squelch.toDouble()

    override fun onIq(buf: ByteArray, len: Int) { if (lock.active) { lock.feed(buf, len); return }; receiver?.process(buf, len) }
    override fun onTapFreq(hz: Long, host: HostApi): Boolean {
        val st = when (mode) { Demod.WFM -> 0.05; Demod.AM -> 0.025; Demod.NFM -> 0.0125; else -> 0.001 }
        val mhz = Math.round(hz / 1e6 / st) * st
        freqMhz = "%.4f".format(mhz); tune(); return true
    }
    override fun onFrame(db: FloatArray) {
        val now = System.currentTimeMillis()
        if (now - lastUi > 250) { lastUi = now; receiver?.let { level = it.rfDb.toFloat() } }
    }

    private fun step(dir: Int) {
        val st = when (mode) { Demod.WFM -> 0.1; Demod.AM -> 0.025; Demod.NFM -> 0.0125; else -> 0.001 }
        freqMhz = "%.4f".format((freqMhz.toDoubleOrNull() ?: 100.0) + dir * st)
        tune()
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("Radio receiver (plays through the phone speaker or headphones)", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((l, f, m) in presets) AssistChip(onClick = { freqMhz = "%.4f".format(f); mode = m; infoText = Info.preset(l).ifEmpty { Info.mode(m) }; tune() }, label = { Text(l) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (m in listOf(Demod.WFM, Demod.NFM, Demod.AM, Demod.USB, Demod.LSB, Demod.CW))
                FilterChip(mode == m, { mode = m; infoText = Info.mode(m); tune() }, { Text(m.label) })
        }
        Text(infoText, style = MaterialTheme.typography.bodySmall)
        AutoLockRow(host, lock, when (mode) { Demod.WFM -> "87.5-108"; Demod.AM -> "118-137"; else -> "144-148" }) { l -> l.firstOrNull()?.let { freqMhz = "%.4f".format(it); tune() } ?: tune() }
        when (mode) {
            Demod.WFM -> FreqSlider(freqMhz, 87.5, 108.0, 0.05, { freqMhz = it }, { tune() })
            Demod.AM -> FreqSlider(freqMhz, 118.0, 137.0, 0.025, { freqMhz = it }, { tune() })
            Demod.NFM -> FreqSlider(freqMhz, 136.0, 174.0, 0.0125, { freqMhz = it }, { tune() })
            else -> FreqSlider(freqMhz, 144.0, 148.0, 0.001, { freqMhz = it }, { tune() })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { step(-1) }) { Text("-") }
            OutlinedTextField(freqMhz, { freqMhz = it }, label = { Text("MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { step(1) }) { Text("+") }
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text("Signal ${"%.0f".format(level)} dBFS", style = MaterialTheme.typography.bodySmall)
        Text("Volume")
        Slider(volume, { volume = it; audio?.volume = it }, valueRange = 0f..1f)
        Text("Squelch ${if (squelch <= -69f) "off" else "%.0f dB".format(squelch)}")
        Slider(squelch, { squelch = it; receiver?.squelchDb = squelchDb() }, valueRange = -70f..-10f)
        if (mode == Demod.CW) {
            Text("CW decoder (tune so the tone sits near 700 Hz):", style = MaterialTheme.typography.bodySmall)
            Text(cwText.ifEmpty { "..." })
            OutlinedButton(onClick = { cwText = "" }) { Text("Clear") }
        }
        Text("Below 24 MHz (HF, CW) turn on Direct sampling in Settings. Amateur satellites: nudge the frequency by hand to follow Doppler.",
            style = MaterialTheme.typography.bodySmall)
    }
}
