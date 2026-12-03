package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.Util
import com.pluone7.rtlsdrtoolkit.ui.PolarPlot

/** Fox-hunting aid: rotate a directional antenna (or yourself) while the phone logs signal strength per compass heading. */
class DirectionModule : Module("Direction") {
    override val defaultFreqHz = 145_500_000L
    override val defaultRate = 2_400_000
    private val buckets = FloatArray(36) { -999f }
    private var bucketsState by mutableStateOf(FloatArray(36) { -999f })
    private var level by mutableFloatStateOf(-120f)
    private var heading by mutableStateOf<Float?>(null)
    private var best by mutableStateOf<Int?>(null)
    private var freq by mutableStateOf("145.500")
    private var hostRef: HostApi? = null
    private var last = 0L
    private var sum = 0.0
    private var n = 0

    override fun onSelected(host: HostApi) { hostRef = host; host.postStatus("Direction: aim the phone the same way as the antenna, then slowly turn.") }

    override fun onFrame(db: FloatArray) {
        sum += Math.pow(10.0, Util.bandDb(db, 4) / 10.0); n++
        val now = System.currentTimeMillis()
        if (now - last < 200) return
        last = now
        val v = (10 * Math.log10(sum / n + 1e-15)).toFloat(); sum = 0.0; n = 0
        level = v
        val az = hostRef?.azimuth(); heading = az
        if (az != null) {
            val b = (az / 10f).toInt().coerceIn(0, 35)
            buckets[b] = if (buckets[b] <= -900f) v else buckets[b] * 0.6f + v * 0.4f
            bucketsState = buckets.copyOf()
            val m = buckets.indices.maxByOrNull { buckets[it] }
            best = if (m != null && buckets[m] > -900f) m * 10 + 5 else null
        }
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("Direction finder", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { freq.toDoubleOrNull()?.let { host.configure((it * 1e6).toLong(), 2_400_000) } }) { Text("Tune") }
        }
        Text("Signal ${"%.1f".format(level)} dBFS    heading ${heading?.let { "%.0f°".format(it) } ?: "no compass"}")
        Text("Strongest bearing: ${best?.let { "$it°" } ?: "-"}", style = MaterialTheme.typography.titleSmall)
        PolarPlot(bucketsState, -90f, -20f)
        OutlinedButton(onClick = { buckets.fill(-999f); bucketsState = buckets.copyOf(); best = null }) { Text("Reset") }
        Text("Works best with a directional antenna (yagi or tape-measure beam); a dipole gives broad nulls at its ends. " +
            "Two bearings from different spots give a fix.", style = MaterialTheme.typography.bodySmall)
    }
}
