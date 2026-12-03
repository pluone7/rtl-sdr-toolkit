package com.pluone7.rtlsdrtoolkit

import android.hardware.usb.UsbDevice
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.adsb.AdsbDecoder
import com.pluone7.rtlsdrtoolkit.adsb.Aircraft
import com.pluone7.rtlsdrtoolkit.dsp.Export
import com.pluone7.rtlsdrtoolkit.dsp.SpectrumEngine
import com.pluone7.rtlsdrtoolkit.ui.Waterfall
import com.pluone7.rtlsdrtoolkit.usb.RtlSdrDevice
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val FFT = 1024

class MainActivity : ComponentActivity() {
    private var device: RtlSdrDevice? = null
    private var engine: SpectrumEngine? = null
    private val waterfall = Waterfall(FFT)

    private var status by mutableStateOf("Plug in the RTL-SDR via USB OTG, then tap Connect.")
    private var spectrum by mutableStateOf(FloatArray(FFT) { -100f })
    private var wfTick by mutableIntStateOf(0)
    private var running by mutableStateOf(false)
    private var recording by mutableStateOf(false)
    private var freqMhz by mutableStateOf("1090.000")
    private var sampleRate by mutableIntStateOf(2_400_000)
    private var autoGain by mutableStateOf(true)
    private var gainIdx by mutableFloatStateOf(0f)
    private var biasTee by mutableStateOf(false)
    private var ppm by mutableStateOf("0")
    private var directSampling by mutableStateOf(false)
    private var tuner by mutableStateOf("")
    private var mode by mutableIntStateOf(0) // 0 = spectrum, 1 = ADS-B
    private val adsb = AdsbDecoder()
    private var aircraftList by mutableStateOf(emptyList<Aircraft>())
    private var adsbMsgs by mutableLongStateOf(0L)
    private var selfTestText by mutableStateOf("")
    private var lastUiMs = 0L

    private val outDir get() = File(getExternalFilesDir(null), "rtlsdr").also { it.mkdirs() }
    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { Screen() } } }
    }

    override fun onDestroy() { disconnect(); super.onDestroy() }

    private fun connect() {
        val dev: UsbDevice = RtlSdrDevice.findDevice(this) ?: run {
            status = "No RTL-SDR found. Check the OTG cable and dongle."; return
        }
        RtlSdrDevice.requestPermission(this, dev) { ok ->
            if (!ok) { status = "USB permission denied."; return@requestPermission }
            val d = RtlSdrDevice.open(this, dev)
            if (d == null) { status = "Could not open the dongle."; return@requestPermission }
            device = d; tuner = d.tunerName
            status = "Connected: tuner ${d.tunerName}, ${d.gains.size} gain steps."
            applySettings()
        }
    }

    private fun disconnect() {
        engine?.stop(); engine = null
        device?.close(); device = null
        running = false; recording = false
    }

    private fun applySettings() {
        val d = device ?: return
        d.setSampleRate(sampleRate)
        d.setPpm(ppm.toIntOrNull() ?: 0)
        d.setDirectSampling(if (directSampling) 2 else 0) // V3 direct sampling uses the Q branch
        d.setBiasTee(biasTee)
        val hz = ((freqMhz.toDoubleOrNull() ?: return) * 1e6).toLong()
        d.setCenterFreq(hz)
        if (autoGain || d.gains.isEmpty()) d.setAutoGain()
        else d.setManualGain(d.gains[gainIdx.toInt().coerceIn(0, d.gains.size - 1)])
    }

    private fun startStop() {
        val d = device ?: return
        if (running) { engine?.stop(); engine = null; running = false; recording = false; return }
        applySettings()
        engine = SpectrumEngine(d, FFT,
            onFrame = { f ->
                spectrum = f; waterfall.push(f); wfTick++
                val now = System.currentTimeMillis()
                if (mode == 1 && now - lastUiMs > 500) {
                    lastUiMs = now; adsb.prune(); aircraftList = adsb.snapshot(); adsbMsgs = adsb.messageCount
                }
            },
            onRaw = if (mode == 1) { b, n -> adsb.process(b, n) } else null,
            onError = { m -> runOnUiThread { status = m; running = false; recording = false } },
        ).also { it.start() }
        running = true
    }

    private fun switchMode(m: Int) {
        if (m == mode) return
        val wasRunning = running
        if (wasRunning) startStop()
        mode = m
        if (m == 1) { freqMhz = "1090.000"; sampleRate = 2_000_000 } else { sampleRate = 2_400_000 }
        status = if (m == 1) "ADS-B: use 1090 MHz at 2 Msps. Aircraft need line of sight; dipole arms about 6.9 cm each, vertical."
        else "Spectrum mode."
        if (wasRunning) startStop()
    }

    private fun exportAircraft() {
        val f = File(outDir, "aircraft-${stamp()}.csv")
        f.bufferedWriter().use { w ->
            w.write("icao,callsign,altitude_ft,speed_kt,heading_deg,vrate_fpm,lat,lon,messages\n")
            for (a in aircraftList) w.write("${a.icaoHex},${a.callsign},${a.altitudeFt ?: ""},${a.speedKt?.toInt() ?: ""}," +
                "${a.headingDeg?.toInt() ?: ""},${a.vRateFpm ?: ""},${a.lat ?: ""},${a.lon ?: ""},${a.messages}\n")
        }
        status = "Aircraft saved: ${f.absolutePath}"
    }

    private fun toggleRecord() {
        val e = engine ?: return
        if (recording) {
            e.stopRecording(); recording = false
            status = "Saved ${"%.1f".format(e.recordedBytes / 1e6)} MB IQ to ${outDir.name}/"
        } else {
            val f = File(outDir, "iq-${freqMhz}MHz-${sampleRate / 1000}k-${stamp()}.cu8")
            e.startRecording(FileOutputStream(f)); recording = true
            status = "Recording to ${f.absolutePath}"
        }
    }

    private fun exportCsv() {
        val d = device ?: return
        val f = File(outDir, "spectrum-${freqMhz}MHz-${stamp()}.csv")
        f.bufferedWriter().use { Export.spectrumCsv(it, d.centerFreq, sampleRate, spectrum) }
        status = "Spectrum saved: ${f.absolutePath}"
    }

    @Composable
    private fun Screen() {
        val d = device
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp).statusBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("RTL-SDR Toolkit", style = MaterialTheme.typography.titleLarge)
            Text(status, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(mode == 0, { switchMode(0) }, { Text("Spectrum") })
                FilterChip(mode == 1, { switchMode(1) }, { Text("ADS-B") })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d == null) Button(onClick = { connect() }) { Text("Connect") }
                else {
                    Button(onClick = { startStop() }) { Text(if (running) "Stop" else "Start") }
                    OutlinedButton(onClick = { disconnect(); status = "Disconnected." }) { Text("Disconnect") }
                }
            }

            SpectrumPlot(spectrum)
            WaterfallView()

            OutlinedTextField(
                value = freqMhz, onValueChange = { freqMhz = it },
                label = { Text("Centre frequency (MHz)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, mhz) in listOf("FM" to "100.000", "Air" to "121.500", "APRS" to "144.390",
                    "ADS-B" to "1090.000", "GSM900" to "945.000")) {
                    AssistChip(onClick = { freqMhz = mhz; if (running) applySettings() }, label = { Text(label) })
                }
            }
            Button(onClick = { applySettings() }, enabled = d != null) { Text("Apply") }

            Row {
                Checkbox(autoGain, { autoGain = it }); Text("Auto gain", Modifier.padding(top = 12.dp))
            }
            if (!autoGain && d != null && d.gains.isNotEmpty()) {
                Text("Gain: ${d.gains[gainIdx.toInt().coerceIn(0, d.gains.size - 1)] / 10.0} dB")
                Slider(gainIdx, { gainIdx = it }, valueRange = 0f..(d.gains.size - 1).toFloat())
            }
            Row {
                Checkbox(biasTee, { biasTee = it }); Text("Bias tee (only with an LNA, never a plain dipole)", Modifier.padding(top = 12.dp))
            }
            Row {
                Checkbox(directSampling, { directSampling = it }); Text("Direct sampling (HF, below 24 MHz)", Modifier.padding(top = 12.dp))
            }
            OutlinedTextField(
                value = ppm, onValueChange = { ppm = it }, label = { Text("PPM correction") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { toggleRecord() }, enabled = running) {
                    Text(if (recording) "Stop recording" else "Record IQ")
                }
                OutlinedButton(onClick = { exportCsv() }, enabled = running) { Text("Export CSV") }
            }
            if (tuner.isNotEmpty()) Text("Tuner: $tuner", style = MaterialTheme.typography.bodySmall)
            if (mode == 1) AdsbPanel()
        }
    }

    @Composable
    private fun SpectrumPlot(db: FloatArray) {
        Canvas(Modifier.fillMaxWidth().height(160.dp)) {
            val lo = -100f; val hi = 0f
            for (g in 1..3) {
                val y = size.height * g / 4f
                drawLine(Color(0x33FFFFFF), Offset(0f, y), Offset(size.width, y))
            }
            drawLine(Color(0x55FFFFFF), Offset(size.width / 2, 0f), Offset(size.width / 2, size.height))
            val path = androidx.compose.ui.graphics.Path()
            for (x in 0 until size.width.toInt()) {
                val v = db[(x * db.size / size.width.toInt()).coerceAtMost(db.size - 1)]
                val y = size.height * (1f - ((v - lo) / (hi - lo)).coerceIn(0f, 1f))
                if (x == 0) path.moveTo(0f, y) else path.lineTo(x.toFloat(), y)
            }
            drawPath(path, Color(0xFF4FC3F7), style = Stroke(2f))
        }
    }

    @Composable
    private fun WaterfallView() {
        wfTick // read to recompose on each new row
        Canvas(Modifier.fillMaxWidth().height(160.dp)) {
            drawImage(
                waterfall.bitmap.asImageBitmap(),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                filterQuality = FilterQuality.Low,
            )
        }
    }

    @Composable
    private fun AdsbPanel() {
        Text("ADS-B: ${aircraftList.size} aircraft, $adsbMsgs valid messages", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { selfTestText = AdsbDecoder.selfTest() }) { Text("Decoder self-test") }
            OutlinedButton(onClick = { exportAircraft() }, enabled = aircraftList.isNotEmpty()) { Text("Export CSV") }
        }
        if (selfTestText.isNotEmpty()) Text(selfTestText, style = MaterialTheme.typography.bodySmall)
        Radar(aircraftList)
        for (a in aircraftList) {
            val pos = if (a.lat != null) "%.3f, %.3f".format(a.lat, a.lon) else "no position yet"
            Text(
                "${a.icaoHex}  ${a.callsign.ifEmpty { "-" }}  ${a.altitudeFt?.let { "$it ft" } ?: "- ft"}  " +
                    "${a.speedKt?.let { "${it.toInt()} kt" } ?: "- kt"}  ${a.headingDeg?.let { "${it.toInt()}°" } ?: "-"}\n$pos  (${a.messages} msgs)",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    /** Plain north-up plot of decoded positions, scaled to fit; no map tiles needed. */
    @Composable
    private fun Radar(list: List<Aircraft>) {
        val pts = list.filter { it.lat != null && it.lon != null }
        Canvas(Modifier.fillMaxWidth().height(240.dp)) {
            val cx = size.width / 2; val cy = size.height / 2
            drawCircle(Color(0x33FFFFFF), size.minDimension / 2 - 4f, Offset(cx, cy), style = Stroke(1f))
            drawCircle(Color(0x33FFFFFF), size.minDimension / 4, Offset(cx, cy), style = Stroke(1f))
            if (pts.isEmpty()) return@Canvas
            val lat0 = pts.map { it.lat!! }.average(); val lon0 = pts.map { it.lon!! }.average()
            val kx = Math.cos(Math.toRadians(lat0))
            val maxR = pts.maxOf { Math.hypot((it.lon!! - lon0) * kx, it.lat!! - lat0) }.coerceAtLeast(0.05)
            val scale = (size.minDimension / 2 - 12f) / maxR.toFloat()
            for (a in pts) {
                val x = cx + ((a.lon!! - lon0) * kx * scale).toFloat()
                val y = cy - ((a.lat!! - lat0) * scale).toFloat()
                drawCircle(Color(0xFFFFB74D), 5f, Offset(x, y))
                a.headingDeg?.let { h ->
                    val r = Math.toRadians(h)
                    drawLine(Color(0xFFFFB74D), Offset(x, y), Offset(x + (Math.sin(r) * 16).toFloat(), y - (Math.cos(r) * 16).toFloat()), 2f)
                }
            }
        }
    }
}
