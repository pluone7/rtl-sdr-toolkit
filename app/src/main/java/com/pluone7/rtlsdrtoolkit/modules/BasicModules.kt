package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.adsb.AdsbDecoder
import com.pluone7.rtlsdrtoolkit.adsb.Aircraft
import com.pluone7.rtlsdrtoolkit.ui.*
import com.pluone7.rtlsdrtoolkit.ui.GeoPlot
import com.pluone7.rtlsdrtoolkit.ui.GeoPoint
import java.io.File

class SpectrumModule : Module("Spectrum") {
    override val defaultFreqHz = 100_000_000L
    @Composable
    override fun Content(host: HostApi) {
        Text("Live spectrum and waterfall are shown above. Use the Settings section below to tune. " +
            "Record IQ saves raw .cu8 files you can open in other SDR tools.", style = MaterialTheme.typography.bodySmall)
    }
}

class AdsbModule : Module("ADS-B") {
    override val defaultFreqHz = 1_090_000_000L
    override val defaultRate = 2_000_000
    private val decoder = AdsbDecoder()
    private var list by mutableStateOf(emptyList<Aircraft>())
    private var msgs by mutableLongStateOf(0L)
    private var selfTest by mutableStateOf("")
    private var lastUi = 0L
    private var zoom by mutableIntStateOf(9)
    private var autoFit by mutableStateOf(true)
    private var follow by mutableStateOf(true)
    private val trails = HashMap<Int, ArrayList<Pair<Double, Double>>>()

    override fun onSelected(host: HostApi) {
        host.postStatus("ADS-B: 1090 MHz at 2 Msps. Dipole vertical, arms about 6.9 cm, line of sight to the sky.")
    }
    override fun onIq(buf: ByteArray, len: Int) { decoder.process(buf, len) }
    override fun onFrame(db: FloatArray) {
        val now = System.currentTimeMillis()
        if (now - lastUi > 500) { lastUi = now; decoder.prune(); list = decoder.snapshot(); for (a in list) if (a.lat != null) { val tr = trails.getOrPut(a.icao) { ArrayList() }; val p = a.lat!! to a.lon!!; if (tr.isEmpty() || tr.last() != p) { tr += p; if (tr.size > 40) tr.removeAt(0) } }; msgs = decoder.messageCount }
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("ADS-B: ${list.size} aircraft, $msgs valid messages", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { selfTest = AdsbDecoder.selfTest() }) { Text("Decoder self-test") }
            OutlinedButton(onClick = {
                val f = File(host.outDir, "aircraft-${host.stamp()}.csv")
                f.bufferedWriter().use { w ->
                    w.write("icao,callsign,altitude_ft,speed_kt,heading_deg,vrate_fpm,lat,lon,messages\n")
                    for (a in list) w.write("${a.icaoHex},${a.callsign},${a.altitudeFt ?: ""},${a.speedKt?.toInt() ?: ""}," +
                        "${a.headingDeg?.toInt() ?: ""},${a.vRateFpm ?: ""},${a.lat ?: ""},${a.lon ?: ""},${a.messages}\n")
                }
                host.postStatus("Aircraft saved: ${f.absolutePath}")
            }, enabled = list.isNotEmpty()) { Text("Export CSV") }
        }
        if (selfTest.isNotEmpty()) Text(selfTest, style = MaterialTheme.typography.bodySmall)
        Tiles.dir = host.outDir.parentFile
        val located = list.filter { it.lat != null }
        val me = host.location()
        val pts = located.map { it.lat!! to it.lon!! } + listOfNotNull(me)
        if (autoFit) zoom = fitZoom(pts)
        val clat = if (pts.isEmpty()) me?.first ?: 20.0 else (pts.minOf { it.first } + pts.maxOf { it.first }) / 2
        val clon = if (pts.isEmpty()) me?.second ?: 78.0 else (pts.minOf { it.second } + pts.maxOf { it.second }) / 2
        TileMap(clat, clon, zoom, located.map { a -> MapMarker(a.lat!!, a.lon!!, a.headingDeg, (a.callsign.ifEmpty { a.icaoHex }) + (a.altitudeFt?.let { " ${it / 100}" } ?: ""), trails[a.icao] ?: emptyList()) }, me)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { autoFit = false; zoom = (zoom - 1).coerceAtLeast(2) }) { Text("Zoom -") }
            OutlinedButton(onClick = { autoFit = false; zoom = (zoom + 1).coerceAtMost(15) }) { Text("Zoom +") }
            OutlinedButton(onClick = { autoFit = true }) { Text("Fit all") }
            OutlinedButton(onClick = { host.requestLocationPermission() }) { Text("My position") }
        }
        if (Tiles.failed) Text("Map tiles need internet. Showing aircraft on a plain grid; positions are still correct.", style = MaterialTheme.typography.bodySmall)
        Text("Map: red arrows are aircraft (label = callsign and flight level), blue dot is you. Map tiles © OpenStreetMap contributors.", style = MaterialTheme.typography.bodySmall)
        for (a in list) {
            val pos = if (a.lat != null) "%.3f, %.3f".format(a.lat, a.lon) else "no position yet"
            Text(
                "${a.icaoHex}  ${a.callsign.ifEmpty { "-" }}  ${a.altitudeFt?.let { "$it ft" } ?: "- ft"}  " +
                    "${a.speedKt?.let { "${it.toInt()} kt" } ?: "- kt"}  ${a.headingDeg?.let { "${it.toInt()}°" } ?: "-"}\n" +
                    "$pos  (${a.messages} msgs)",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
