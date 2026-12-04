package com.pluone7.rtlsdrtoolkit

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.usb.UsbDevice
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import com.pluone7.rtlsdrtoolkit.dsp.Export
import com.pluone7.rtlsdrtoolkit.dsp.SpectrumEngine
import com.pluone7.rtlsdrtoolkit.modules.*
import com.pluone7.rtlsdrtoolkit.ui.LinePlot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import com.pluone7.rtlsdrtoolkit.ui.Waterfall
import com.pluone7.rtlsdrtoolkit.usb.RtlSdrDevice
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val FFT = 1024

class MainActivity : ComponentActivity(), HostApi, SensorEventListener, LocationListener {
    private var dev: RtlSdrDevice? = null
    private var engine: SpectrumEngine? = null
    private val waterfall = Waterfall(FFT)
    private val ui = Handler(Looper.getMainLooper())

    override val device: RtlSdrDevice? get() = dev
    override var running by mutableStateOf(false)
        private set
    override var spectrum by mutableStateOf(FloatArray(FFT) { -100f })
        private set
    override var sampleRate by mutableIntStateOf(2_400_000)
        private set
    override var centerHz by mutableLongStateOf(100_000_000L)
        private set
    override val outDir get() = File(getExternalFilesDir(null), "rtlsdr").also { it.mkdirs() }

    private var status by mutableStateOf("Plug in the RTL-SDR via USB OTG, then tap Connect.")
    private var wfTick by mutableIntStateOf(0)
    private var recording by mutableStateOf(false)
    private var freqMhz by mutableStateOf("100.000")
    private var autoGain by mutableStateOf(true)
    private var gainIdx by mutableFloatStateOf(0f)
    private var biasTee by mutableStateOf(false)
    private var ppm by mutableStateOf("0")
    private var directSampling by mutableStateOf(false)
    private var tuner by mutableStateOf("")
    private var showSettings by mutableStateOf(false)
    private var schedStart by mutableStateOf("1")
    private var schedLen by mutableStateOf("5")
    private var schedInfo by mutableStateOf("")

    private val modules: List<Module> = listOf(
        SpectrumModule(), RadioModule(), ScannerModule(), AdsbModule(), AprsModule(), AisModule(), AptModule(),
        SondeModule(), GsmModule(), LoggerModule(), DirectionModule(), IsmModule(), SatModule(), DmrModule(), VoiceScanModule(),
    )
    private var sel by mutableIntStateOf(0)

    // location + compass
    private var lastLoc: Location? = null
    private var az: Float? = null
    private val rot = FloatArray(9); private val ori = FloatArray(3)

    private val locPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startLocation() else status = "Location permission denied; GPS-tagged features will be limited."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocation()
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { Screen() } } }
    }

    override fun onDestroy() { disconnect(); (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(this); super.onDestroy() }

    // ---- HostApi ----
    override fun postStatus(msg: String) { ui.post { status = msg } }
    override fun location(): Pair<Double, Double>? = lastLoc?.let { it.latitude to it.longitude }
    override fun azimuth(): Float? = az
    override fun requestLocationPermission() { locPerm.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
    override fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    override fun configure(centerHz: Long, rate: Int) {
        this.centerHz = centerHz; sampleRate = rate
        freqMhz = "%.6f".format(centerHz / 1e6)
        dev?.let { d -> d.setSampleRate(rate); d.setCenterFreq(centerHz) }
    }
    override fun notifyUser(title: String, text: String) {
        runCatching {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("alerts", "Alerts", NotificationManager.IMPORTANCE_DEFAULT))
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
            }
            nm.notify((System.currentTimeMillis() % 100000).toInt(),
                NotificationCompat.Builder(this, "alerts").setSmallIcon(android.R.drawable.stat_notify_more)
                    .setContentTitle(title).setContentText(text).build())
        }
        postStatus("$title: $text")
    }

    private fun startLocation() {
        runCatching {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            lastLoc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, this)
        }
    }
    override fun onLocationChanged(l: Location) { lastLoc = l }
    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        SensorManager.getOrientation(rot, ori)
        az = ((Math.toDegrees(ori[0].toDouble()) + 360) % 360).toFloat()
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---- device control ----
    private fun connect() {
        val d: UsbDevice = RtlSdrDevice.findDevice(this) ?: run { status = "No RTL-SDR found. Check the OTG cable and dongle."; return }
        RtlSdrDevice.requestPermission(this, d) { ok ->
            if (!ok) { status = "USB permission denied."; return@requestPermission }
            val o = RtlSdrDevice.open(this, d)
            if (o == null) { status = "Could not open the dongle."; return@requestPermission }
            dev = o; tuner = o.tunerName
            status = "Connected: tuner ${o.tunerName}, ${o.gains.size} gain steps."
            applySettings()
        }
    }

    private fun disconnect() {
        engine?.stop(); engine = null
        modules[sel].onStop()
        dev?.close(); dev = null
        running = false; recording = false
    }

    private fun applySettings() {
        val d = dev ?: return
        d.setSampleRate(sampleRate)
        d.setPpm(ppm.toIntOrNull() ?: 0)
        d.setDirectSampling(if (directSampling) 2 else 0)
        d.setBiasTee(biasTee)
        val hz = ((freqMhz.toDoubleOrNull() ?: return) * 1e6).toLong()
        centerHz = hz
        d.setCenterFreq(hz)
        if (autoGain || d.gains.isEmpty()) d.setAutoGain()
        else d.setManualGain(d.gains[gainIdx.toInt().coerceIn(0, d.gains.size - 1)])
    }

    private fun startStop() {
        val d = dev ?: return
        if (running) { engine?.stop(); engine = null; modules[sel].onStop(); running = false; recording = false; return }
        applySettings()
        val m = modules[sel]
        engine = SpectrumEngine(d, FFT,
            onFrame = { f -> spectrum = f; waterfall.push(f); wfTick++; m.onFrame(f) },
            onError = { msg -> runOnUiThread { status = msg; running = false; recording = false } },
            onRaw = { b, n -> m.onIq(b, n) },
        ).also { it.start() }
        running = true
        m.onStart(this)
    }

    private fun selectModule(i: Int) {
        if (i == sel) return
        val was = running
        if (was) startStop()
        modules[sel].onStop()
        sel = i
        val m = modules[i]
        sampleRate = m.defaultRate
        centerHz = m.defaultFreqHz
        freqMhz = "%.6f".format(m.defaultFreqHz / 1e6)
        status = m.title
        m.onSelected(this)
        if (was) startStop()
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

    private fun scheduleRecording() {
        val startMin = schedStart.toDoubleOrNull() ?: return
        val lenMin = schedLen.toDoubleOrNull() ?: return
        schedInfo = "Scheduled: start in ${startMin} min for ${lenMin} min (keep the app open)."
        ui.postDelayed({
            if (dev == null) { schedInfo = "Schedule skipped: not connected."; return@postDelayed }
            if (!running) startStop()
            if (!recording) toggleRecord()
            schedInfo = "Scheduled recording running."
            ui.postDelayed({ if (recording) toggleRecord(); schedInfo = "Scheduled recording finished." }, (lenMin * 60_000).toLong())
        }, (startMin * 60_000).toLong())
    }

    private fun exportCsv() {
        val d = dev ?: return
        val f = File(outDir, "spectrum-${freqMhz}MHz-${stamp()}.csv")
        f.bufferedWriter().use { Export.spectrumCsv(it, d.centerFreq, sampleRate, spectrum) }
        status = "Spectrum saved: ${f.absolutePath}"
    }

    @Composable
    private fun Screen() {
        val d = dev
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp).statusBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("RTL-SDR Toolkit", style = MaterialTheme.typography.titleLarge)
            Text(status, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                modules.forEachIndexed { i, m -> FilterChip(sel == i, { selectModule(i) }, { Text(m.title) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d == null) Button(onClick = { connect() }) { Text("Connect") }
                else {
                    Button(onClick = { startStop() }) { Text(if (running) "Stop" else "Start") }
                    OutlinedButton(onClick = { disconnect(); status = "Disconnected." }) { Text("Disconnect") }
                }
            }
            Text("%.4f MHz  |  %d ksps".format(centerHz / 1e6, sampleRate / 1000), style = MaterialTheme.typography.bodySmall)
            Text("Tap or drag on the spectrum or waterfall to tune", style = MaterialTheme.typography.labelSmall)
            Box(Modifier.tapTune()) { LinePlot(spectrum, -100f, 0f, 120) }
            Box(Modifier.tapTune()) { WaterfallView() }

            HorizontalDivider()
            modules[sel].Content(this@MainActivity)
            HorizontalDivider()

            TextButton(onClick = { showSettings = !showSettings }) { Text(if (showSettings) "Hide settings" else "Settings, recording, schedule") }
            if (showSettings) {
                OutlinedTextField(freqMhz, { freqMhz = it }, label = { Text("Centre frequency (MHz)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { applySettings() }, enabled = d != null) { Text("Apply") }
                Row { Checkbox(autoGain, { autoGain = it }); Text("Auto gain", Modifier.padding(top = 12.dp)) }
                if (!autoGain && d != null && d.gains.isNotEmpty()) {
                    Text("Gain: ${d.gains[gainIdx.toInt().coerceIn(0, d.gains.size - 1)] / 10.0} dB")
                    Slider(gainIdx, { gainIdx = it }, valueRange = 0f..(d.gains.size - 1).toFloat())
                }
                Row { Checkbox(biasTee, { biasTee = it }); Text("Bias tee (only with an LNA, never a plain dipole)", Modifier.padding(top = 12.dp)) }
                Row { Checkbox(directSampling, { directSampling = it }); Text("Direct sampling (HF, below 24 MHz)", Modifier.padding(top = 12.dp)) }
                OutlinedTextField(ppm, { ppm = it }, label = { Text("PPM correction") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { toggleRecord() }, enabled = running) { Text(if (recording) "Stop recording" else "Record IQ") }
                    OutlinedButton(onClick = { exportCsv() }, enabled = running) { Text("Export CSV") }
                }
                Text("Scheduled IQ recording", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(schedStart, { schedStart = it }, label = { Text("Start in (min)") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(schedLen, { schedLen = it }, label = { Text("Length (min)") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedButton(onClick = { scheduleRecording() }, enabled = d != null) { Text("Schedule") }
                if (schedInfo.isNotEmpty()) Text(schedInfo, style = MaterialTheme.typography.bodySmall)
                if (tuner.isNotEmpty()) Text("Tuner: $tuner", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    /** Tap or drag release on a spectrum view tunes the active tab to that frequency. */
    private fun Modifier.tapTune(): Modifier = this
        .pointerInput(Unit) { detectTapGestures { o -> tuneFraction(o.x / size.width) } }
        .pointerInput(Unit) {
            var lastX = 0f
            detectDragGestures(onDragEnd = { tuneFraction(lastX / size.width) }) { change, _ -> lastX = change.position.x }
        }

    private fun tuneFraction(frac: Float) {
        if (!running) { status = "Press Start, then tap the spectrum to tune."; return }
        val hz = (centerHz + (frac.coerceIn(0f, 1f) - 0.5) * sampleRate).toLong()
        if (!modules[sel].onTapFreq(hz, this)) status = "This tab cannot be tuned by tapping the spectrum."
        else status = "Tuned %.4f MHz".format(hz / 1e6)
    }

    @Composable
    private fun WaterfallView() {
        wfTick
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            drawImage(waterfall.bitmap.asImageBitmap(), dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low)
        }
    }
}
