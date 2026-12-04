package com.pluone7.rtlsdrtoolkit.modules

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.*
import com.pluone7.rtlsdrtoolkit.ui.GeoPlot
import com.pluone7.rtlsdrtoolkit.ui.GeoPoint
import java.io.File
import java.io.FileOutputStream

/** APRS (AX.25 over 1200 baud AFSK) from licensed amateur stations. Default 144.390 MHz; edit for your region. */
class AprsModule : Module("APRS") {
    override val defaultFreqHz = 144_390_000L
    override val defaultRate = 1_200_000
    private var freq by mutableStateOf("144.390")
    private var packets by mutableStateOf(emptyList<AprsPacket>())
    private var total by mutableIntStateOf(0)
    private var level by mutableFloatStateOf(-100f)
    @Volatile private var rx: Receiver? = null
    private var hostRef: HostApi? = null
    private val lock = AutoLock()

    private fun tune() {
        val h = hostRef ?: return
        val f = (freq.toDoubleOrNull() ?: return) * 1e6
        h.configure((f - 100_000).toLong(), 1_200_000)
        val afsk = Afsk1200()
        val hdlc = HdlcDecoder { bytes, _ ->
            Ax25.parse(bytes, System.currentTimeMillis())?.let { p -> total++; packets = (listOf(p) + packets).take(100) }
        }
        val slicer = BitSlicer(40.0, hdlc, false)
        rx = Receiver(Demod.NFM, 1_200_000, -100_000.0) { a, n -> for (i in 0 until n) slicer.push(afsk.demod(a[i])) }
    }
    override fun onSelected(host: HostApi) { hostRef = host; tune() }
    override fun onStart(host: HostApi) { hostRef = host; tune() }
    override fun onStop() { rx = null }
    override fun onTapFreq(hz: Long, host: HostApi): Boolean { freq = "%.4f".format(Math.round(hz / 12_500.0) * 0.0125); tune(); return true }
    override fun onIq(buf: ByteArray, len: Int) { if (lock.active) { lock.feed(buf, len); return }; rx?.let { it.process(buf, len); level = it.rfDb.toFloat() } }

    @Composable
    override fun Content(host: HostApi) {
        AutoLockRow(host, lock, "144-146") { l -> l.firstOrNull()?.let { freq = "%.4f".format(it) }; tune() }
        FreqSlider(freq, 144.0, 146.0, 0.0125, { freq = it }, { tune() })
        Text("APRS: $total packets decoded", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text("Signal ${"%.0f".format(level)} dBFS. Common APRS frequencies: 144.390 (Americas, India), 144.800 (Europe/Africa), 145.825 (ISS digipeater).",
            style = MaterialTheme.typography.bodySmall)
        val pts = packets.filter { it.lat != null }.distinctBy { it.src }
        GeoPlot(pts.map { GeoPoint(it.lat!!, it.lon!!, 0f, it.course?.toDouble()) })
        for (p in packets.take(40)) Text(
            "${p.src}  ${p.lat?.let { "%.4f, %.4f".format(it, p.lon) } ?: ""}${p.speedKt?.let { "  $it kt" } ?: ""}\n${p.info.take(90)}",
            style = MaterialTheme.typography.bodySmall)
    }
}

/** AIS ship positions on 161.975 / 162.025 MHz (two channels decoded at once). */
class AisModule : Module("AIS") {
    override val defaultFreqHz = 162_000_000L
    override val defaultRate = 1_200_000
    private val table = HashMap<Long, Vessel>()
    private var vessels by mutableStateOf(emptyList<Vessel>())
    private var total by mutableIntStateOf(0)
    private var rxs: List<Receiver> = emptyList()

    private fun build() {
        fun chan(offset: Double): Receiver {
            val hdlc = HdlcDecoder { bytes, bits ->
                synchronized(table) {
                    Ais.decode(bytes, bits, table, System.currentTimeMillis())
                    total++
                    vessels = table.values.map { it.copy() }.sortedByDescending { it.last }
                }
            }
            val slicer = PhaseSlicer(5, true) { hdlc.bit(it) }
            return Receiver(Demod.DATA, 1_200_000, offset) { a, n -> for (i in 0 until n) slicer.push(a[i]) }
        }
        rxs = listOf(chan(+25_000.0), chan(-25_000.0)) // 161.975 and 162.025 relative to the 162.000 centre
    }
    override fun onSelected(host: HostApi) { host.configure(162_000_000L, 1_200_000); build(); host.postStatus("AIS: marine VHF antenna near a coast or port works best.") }
    override fun onStart(host: HostApi) { host.configure(162_000_000L, 1_200_000); build() }
    override fun onStop() { rxs = emptyList() }
    override fun onIq(buf: ByteArray, len: Int) { for (r in rxs) r.process(buf, len) }

    @Composable
    override fun Content(host: HostApi) {
        Text("AIS: $total valid messages, ${vessels.size} vessels", style = MaterialTheme.typography.titleMedium)
        GeoPlot(vessels.filter { it.lat != null }.map { GeoPoint(it.lat!!, it.lon!!, 0f, it.cog) })
        for (v in vessels.take(40)) Text(
            "${v.mmsi}  ${v.name.ifEmpty { "-" }}  ${v.sogKt?.let { "%.1f kt".format(it) } ?: "- kt"}  ${v.cog?.let { "%.0f°".format(it) } ?: ""}\n" +
                (if (v.lat != null) "%.4f, %.4f".format(v.lat, v.lon) else "no position yet") + "  (${v.count} msgs)",
            style = MaterialTheme.typography.bodySmall)
    }
}

/** NOAA weather-satellite (APT, 137 MHz) pictures. Meteor-M LRPT is a different, digital format and is not decoded. */
class AptModule : Module("Weather sat") {
    override val defaultFreqHz = 137_100_000L
    override val defaultRate = 1_200_000
    private var freq by mutableStateOf("137.100")
    private var rowsState by mutableIntStateOf(0)
    private var level by mutableFloatStateOf(-100f)
    private var apt: AptDecoder? = null
    @Volatile private var rx: Receiver? = null
    private var hostRef: HostApi? = null

    private fun tune() {
        val h = hostRef ?: return
        val f = (freq.toDoubleOrNull() ?: return) * 1e6
        h.configure((f - 100_000).toLong(), 1_200_000)
        val d = apt ?: AptDecoder { rowsState = apt?.rows ?: 0 }.also { apt = it }
        rx = Receiver(Demod.APT, 1_200_000, -100_000.0) { a, n -> d.process(a, n) }
    }
    override fun onSelected(host: HostApi) { hostRef = host; tune() }
    override fun onStart(host: HostApi) { hostRef = host; tune() }
    override fun onStop() { rx = null }
    override fun onIq(buf: ByteArray, len: Int) { rx?.let { it.process(buf, len); level = it.rfDb.toFloat() } }

    @Composable
    override fun Content(host: HostApi) {
        Text("NOAA APT image: $rowsState lines", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((l, f) in listOf("NOAA 15" to "137.620", "NOAA 18" to "137.9125", "NOAA 19" to "137.100"))
                AssistChip(onClick = { freq = f; tune() }, label = { Text(l) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text("Signal ${"%.0f".format(level)} dBFS. Start just before a pass; a V-dipole (120° apart arms, about 53 cm each, horizontal) or a turnstile works best. Doppler moves the signal by a few kHz.",
            style = MaterialTheme.typography.bodySmall)
        apt?.let { d ->
            rowsState
            Image(d.bitmap.asImageBitmap(), null, Modifier.fillMaxWidth().height(380.dp), contentScale = ContentScale.FillWidth)
            OutlinedButton(onClick = {
                val f = File(host.outDir, "apt-${host.stamp()}.png")
                FileOutputStream(f).use { d.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                host.postStatus("Image saved: ${f.absolutePath}")
            }) { Text("Save PNG") }
        }
    }
}
