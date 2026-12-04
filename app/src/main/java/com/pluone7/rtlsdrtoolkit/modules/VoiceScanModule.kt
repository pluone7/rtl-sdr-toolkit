package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.AudioOut
import com.pluone7.rtlsdrtoolkit.dsp.Demod
import com.pluone7.rtlsdrtoolkit.dsp.Receiver
import java.io.File
import java.util.Locale

/**
 * Hardware-scanner style channel scanner: steps through a list of channels, stops on activity, plays the audio
 * (narrow FM or AM), and resumes after the channel goes quiet. Works only on unencrypted analogue voice. Digital
 * and encrypted systems (P25, TETRA, DMR with encryption, etc.) are not decoded. Enter only channels you are
 * legally allowed to monitor where you live: rules for non-broadcast services differ between countries.
 */
class VoiceScanModule : Module("Voice scan") {
    override val defaultFreqHz = 446_000_000L
    override val defaultRate = 1_200_000

    data class Ch(val mhz: Double, val am: Boolean)
    data class Hit(val time: Long, val mhz: Double, val seconds: Double, val peakDb: Float)

    private var listText by mutableStateOf("446.00625\n446.01875\n446.03125\n446.04375\n446.05625\n446.06875\n446.08125\n446.09375")
    private var threshold by mutableFloatStateOf(-40f)
    private var holdSec by mutableFloatStateOf(2f)
    private var volume by mutableFloatStateOf(0.8f)
    private var status by mutableStateOf("stopped")
    private var hits by mutableStateOf(emptyList<Hit>())
    private var levels by mutableStateOf(emptyMap<Double, Float>())
    private var lockMhz by mutableStateOf("")
    private val locked = HashSet<Double>() // skip list

    private var chans = emptyList<Ch>()
    private var idx = 0
    private var state = 0 // 0 settle, 1 measure, 2 listening
    private var skip = 0
    private var meas = 0
    private var maxDb = -200f
    private var quietChunks = 0
    private var heardChunks = 0
    private var peak = -200f
    private var startMs = 0L
    @Volatile private var receiver: Receiver? = null
    private var audio: AudioOut? = null
    private var hostRef: HostApi? = null
    private val lock = AutoLock()
    private var presetNote by mutableStateOf("")

    private fun parse(): List<Ch> = listText.lines().mapNotNull { l ->
        val s = l.trim(); if (s.isEmpty()) return@mapNotNull null
        val am = s.endsWith("a", true)
        s.trimEnd('a', 'A', ' ').toDoubleOrNull()?.let { Ch(it, am) }
    }.filter { it.mhz in 24.0..1766.0 && it.mhz !in locked }

    private fun presetList(kind: String) {
        listText = when (kind) {
            "PMR446" -> (0 until 16).joinToString("\n") { "%.5f".format(446.00625 + 0.0125 * it) }
            "Marine VHF" -> listOf(156.3, 156.35, 156.4, 156.45, 156.5, 156.55, 156.6, 156.65, 156.7, 156.75, 156.8, 156.85, 156.9, 156.95, 157.0, 161.5, 161.6, 161.7).joinToString("\n")
            "Air (AM)" -> listOf(118.1, 118.7, 119.1, 120.5, 121.5, 121.9, 122.8, 123.45, 124.4, 125.5, 126.7, 127.5, 128.8).joinToString("\n") { "${it}a" }
            "Ham 2m/70cm" -> listOf(144.8, 145.0, 145.5, 145.8, 145.825, 146.52, 430.0, 433.5, 438.0, 439.0).joinToString("\n")
            "CB 27 MHz" -> "" // below RTL range without upconverter
            else -> listText
        }
    }

    override fun onSelected(host: HostApi) { hostRef = host; host.postStatus("Voice scan: edit the channel list (MHz per line, add 'a' for AM), then Start.") }
    override fun onStart(host: HostApi) {
        hostRef = host
        audio = AudioOut().also { it.volume = volume; it.start() }
        chans = parse(); idx = 0
        if (chans.isEmpty()) { status = "no valid channels"; return }
        goto(0)
    }
    override fun onStop() { audio?.release(); audio = null; receiver = null; status = "stopped" }

    private fun goto(i: Int) {
        val h = hostRef ?: return
        if (chans.isEmpty()) return
        idx = ((i % chans.size) + chans.size) % chans.size
        val c = chans[idx]
        h.configure((c.mhz * 1e6 - 100_000).toLong(), 1_200_000)
        receiver = Receiver(if (c.am) Demod.AM else Demod.NFM, 1_200_000, -100_000.0) { a, n -> if (state == 2) audio?.write(a, n) }
        state = 0; skip = 3; meas = 0; maxDb = -200f
        status = "scanning %.5f MHz".format(c.mhz)
    }

    override fun onIq(buf: ByteArray, len: Int) {
        if (lock.active) { lock.feed(buf, len); return }
        val r = receiver ?: return
        r.process(buf, len)
        val db = r.rfDb.toFloat()
        when (state) {
            0 -> { if (skip-- <= 0) { state = 1; meas = 0; maxDb = -200f } }
            1 -> {
                if (db > maxDb) maxDb = db
                if (++meas >= 2) {
                    val c = chans[idx]
                    levels = levels + (c.mhz to maxDb)
                    if (maxDb > threshold) {
                        state = 2; quietChunks = 0; heardChunks = 0; peak = maxDb; startMs = System.currentTimeMillis()
                        status = "ACTIVE %.5f MHz  %.0f dB".format(c.mhz, maxDb)
                    } else goto(idx + 1)
                }
            }
            2 -> {
                if (db > peak) peak = db
                heardChunks++
                if (db > threshold) quietChunks = 0 else quietChunks++
                // chunks arrive about every 100-200 ms; hold time is converted using elapsed wall clock
                val quietMs = quietChunks * (System.currentTimeMillis() - startMs) / maxOf(1, heardChunks)
                if (quietMs > holdSec * 1000) {
                    val c = chans[idx]
                    val dur = (System.currentTimeMillis() - startMs) / 1000.0
                    val hit = Hit(System.currentTimeMillis(), c.mhz, dur, peak)
                    hits = (listOf(hit) + hits).take(100)
                    hostRef?.let { h -> runCatching { File(h.outDir, "voice-scan-log.csv").appendText(String.format(Locale.US, "%d,%.5f,%.1f,%.1f\n", hit.time, hit.mhz, hit.seconds, hit.peakDb)) } }
                    goto(idx + 1)
                }
            }
        }
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("Voice scanner: $status", style = MaterialTheme.typography.titleMedium)
        Text("Unencrypted analogue FM/AM voice only. Encrypted or digital systems are not decoded. Check the rules for monitoring non-broadcast services where you live (in some countries, including parts of India, listening to police or other official services is restricted).", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in listOf("PMR446", "Marine VHF", "Air (AM)", "Ham 2m/70cm")) FilterChip(false, { presetList(k); presetNote = Info.voicePreset(k) }, { Text(k) })
        }
        if (presetNote.isNotEmpty()) Text(presetNote, style = MaterialTheme.typography.bodySmall)
        AutoLockRow(host, lock, "430-440", 12) { l ->
            if (l.isNotEmpty()) { listText = l.sorted().joinToString("\n") { "%.5f".format(it) }; chans = parse(); idx = 0 }
            goto(0)
        }
        OutlinedTextField(listText, { listText = it }, label = { Text("Channels (MHz per line, 'a' suffix = AM). Stop and Start to apply.") }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp))
        Text("Stop threshold ${"%.0f".format(threshold)} dBFS (raise it if the scanner stops on noise)")
        Slider(threshold, { threshold = it }, valueRange = -70f..-10f)
        Text("Hold ${"%.1f".format(holdSec)} s after the channel goes quiet")
        Slider(holdSec, { holdSec = it }, valueRange = 0.5f..6f)
        Text("Volume")
        Slider(volume, { volume = it; audio?.volume = it }, valueRange = 0f..1f)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(lockMhz, { lockMhz = it }, label = { Text("Skip MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { lockMhz.toDoubleOrNull()?.let { locked += it; listText = listText.lines().filter { l -> l.trim().trimEnd('a', 'A').toDoubleOrNull() != it }.joinToString("\n") } }) { Text("Skip") }
        }
        Text("Activity log (also saved to voice-scan-log.csv)", style = MaterialTheme.typography.titleSmall)
        val f = java.text.SimpleDateFormat("HH:mm:ss", Locale.US)
        for (h in hits.take(30)) Text("${f.format(java.util.Date(h.time))}  %.5f MHz  %.0f s  %.0f dB".format(h.mhz, h.seconds, h.peakDb), style = MaterialTheme.typography.bodySmall)
    }
}
