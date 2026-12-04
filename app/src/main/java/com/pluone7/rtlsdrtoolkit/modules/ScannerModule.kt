package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.Sweeper
import com.pluone7.rtlsdrtoolkit.dsp.Util
import com.pluone7.rtlsdrtoolkit.ui.LinePlot
import java.io.File
import java.util.Locale

/** Band scanner: FM, TV, DAB, air, marine, ham, ISM, GSM and custom ranges. Also serves as a spectrum survey / emissions peak finder. */
class ScannerModule : Module("Scanner") {
    override val defaultRate = 2_000_000
    override val defaultFreqHz = 100_000_000L

    data class Band(val name: String, val startMhz: Double, val stopMhz: Double)
    private val bands = listOf(
        Band("FM", 87.5, 108.0), Band("Air", 118.0, 137.0), Band("NOAA sat", 137.0, 138.0),
        Band("2m ham", 144.0, 148.0), Band("Marine", 156.0, 163.0), Band("TV/DAB III", 174.0, 240.0),
        Band("ISM 433", 432.0, 435.0), Band("UHF TV", 470.0, 600.0), Band("GSM900", 935.0, 960.0),
        Band("GSM1800", 1805.0, 1880.0),
    )
    private var band by mutableIntStateOf(0)
    private var custStart by mutableStateOf("88")
    private var custStop by mutableStateOf("108")
    private var useCustom by mutableStateOf(false)
    private var power by mutableStateOf(FloatArray(0))
    private var peakList by mutableStateOf(emptyList<Pair<Double, Float>>())
    private var progress by mutableFloatStateOf(0f)
    private var sweeps by mutableIntStateOf(0)
    private var sw: Sweeper? = null
    private var hostRef: HostApi? = null

    override fun onSelected(host: HostApi) { hostRef = host; host.postStatus("Scanner: choose a band, then Start.") }

    override fun onStart(host: HostApi) {
        hostRef = host
        val (a, b) = if (useCustom) (custStart.toDoubleOrNull() ?: 88.0) to (custStop.toDoubleOrNull() ?: 108.0)
        else bands[band].startMhz to bands[band].stopMhz
        host.configure((a * 1e6).toLong() + 600_000, 2_000_000)
        sw = Sweeper(host, (a * 1e6).toLong(), (b * 1e6).toLong()) { p ->
            power = p; sweeps++
            peakList = sw?.peaks(p) ?: emptyList()
        }.also { it.begin() }
    }
    override fun onStop() { sw = null }
    override fun onIq(buf: ByteArray, len: Int) { sw?.let { it.feed(buf, len); progress = it.progress } }

    private fun label(mhz: Double): String {
        if (!useCustom && bands[band].name == "TV/DAB III") DAB.minByOrNull { Math.abs(it.second - mhz) }?.let {
            if (Math.abs(it.second - mhz) < 0.4) return "DAB ${it.first}"
        }
        return ""
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("Band scanner (sweeps while running; stop and start again to change band)", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            bands.forEachIndexed { i, b -> FilterChip(!useCustom && band == i, { band = i; useCustom = false }, { Text(b.name) }) }
            FilterChip(useCustom, { useCustom = true }, { Text("Custom") })
        }
        Text(if (useCustom) Info.band("") else Info.band(bands[band].name), style = MaterialTheme.typography.bodySmall)
        if (useCustom) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(custStart, { custStart = it }, label = { Text("Start MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(custStop, { custStop = it }, label = { Text("Stop MHz") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Text("Sweeps: $sweeps   step progress ${"%.0f".format(progress * 100)}%", style = MaterialTheme.typography.bodySmall)
        val p = power
        if (p.isNotEmpty()) {
            LinePlot(p, Util.median(p) - 10f, Util.median(p) + 50f, 150)
            val sw0 = sw
            OutlinedButton(onClick = {
                val f = File(host.outDir, "scan-${host.stamp()}.csv")
                val a = if (useCustom) (custStart.toDoubleOrNull() ?: 88.0) else bands[band].startMhz
                f.bufferedWriter().use { w ->
                    w.write("frequency_hz,power_db\n")
                    for (i in p.indices) w.write(String.format(Locale.US, "%d,%.2f\n", (a * 1e6 + i * 2_000_000.0 / 1024).toLong(), p[i]))
                }
                host.postStatus("Scan saved: ${f.absolutePath}")
            }) { Text("Save scan CSV") }
        }
        Text("Strongest signals", style = MaterialTheme.typography.titleSmall)
        for ((f, v) in peakList.take(30)) Text("%.3f MHz   %.1f dB  %s".format(f / 1e6, v, label(f / 1e6)), style = MaterialTheme.typography.bodySmall)
        Text("Levels are relative to the dongle (dBFS), not calibrated field strength.", style = MaterialTheme.typography.bodySmall)
    }

    companion object {
        val DAB = listOf(
            "5A" to 174.928, "5B" to 176.640, "5C" to 178.352, "5D" to 180.064, "6A" to 181.936, "6B" to 183.648,
            "6C" to 185.360, "6D" to 187.072, "7A" to 188.928, "7B" to 190.640, "7C" to 192.352, "7D" to 194.064,
            "8A" to 195.936, "8B" to 197.648, "8C" to 199.360, "8D" to 201.072, "9A" to 202.928, "9B" to 204.640,
            "9C" to 206.352, "9D" to 208.064, "10A" to 209.936, "10B" to 211.648, "10C" to 213.360, "10D" to 215.072,
            "11A" to 216.928, "11B" to 218.640, "11C" to 220.352, "11D" to 222.064, "12A" to 223.936, "12B" to 225.648,
            "12C" to 227.360, "12D" to 229.072, "13A" to 230.784, "13B" to 232.496, "13C" to 234.208,
        )
    }
}
