package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.runtime.Composable
import com.pluone7.rtlsdrtoolkit.usb.RtlSdrDevice
import java.io.File

/** What the host app offers each feature module. */
interface HostApi {
    val device: RtlSdrDevice?
    val running: Boolean
    /** Latest averaged spectrum in dB, 1024 bins, centre bin = centre frequency. */
    val spectrum: FloatArray
    val sampleRate: Int
    val centerHz: Long
    val outDir: File
    fun postStatus(msg: String)
    /** Change centre frequency and sample rate (works while running). */
    fun configure(centerHz: Long, rate: Int = sampleRate)
    /** Latitude/longitude of the phone, or null if no fix. */
    fun location(): Pair<Double, Double>?
    /** Compass azimuth in degrees (0 = north), or null if unavailable. */
    fun azimuth(): Float?
    fun requestLocationPermission()
    fun notifyUser(title: String, text: String)
    fun stamp(): String
}

/** One tab of the app. IQ callbacks run on the read thread; keep them fast. */
abstract class Module(val title: String) {
    open val defaultFreqHz: Long = 100_000_000L
    open val defaultRate: Int = 2_400_000
    open fun onSelected(host: HostApi) {}
    open fun onStart(host: HostApi) {}
    open fun onStop() {}
    open fun onIq(buf: ByteArray, len: Int) {}
    /** Averaged spectrum frame (about every 10 ms while running). */
    open fun onFrame(db: FloatArray) {}
    /** User tapped the spectrum or waterfall at an absolute frequency. Return false if this tab cannot tune that way. */
    open fun onTapFreq(hz: Long, host: HostApi): Boolean = false
    @Composable abstract fun Content(host: HostApi)
}
