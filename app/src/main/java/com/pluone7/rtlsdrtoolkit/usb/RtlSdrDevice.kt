package com.pluone7.rtlsdrtoolkit.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build

/** An opened RTL-SDR dongle. Not thread-safe for tuning vs. reading except where noted. */
class RtlSdrDevice private constructor(
    private val connection: UsbDeviceConnection,
    private var handle: Long,
) {
    val tunerName: String = when (RtlSdrNative.getTunerType(handle)) {
        1 -> "E4000"; 2 -> "FC0012"; 3 -> "FC0013"; 4 -> "FC2580"
        5 -> "R820T"; 6 -> "R828D"; else -> "Unknown"
    }
    val gains: IntArray = RtlSdrNative.getTunerGains(handle)

    fun setSampleRate(hz: Int) = RtlSdrNative.setSampleRate(handle, hz)
    fun setCenterFreq(hz: Long) = RtlSdrNative.setCenterFreq(handle, hz)
    val centerFreq: Long get() = RtlSdrNative.getCenterFreq(handle)
    fun setAutoGain() { RtlSdrNative.setTunerGainMode(handle, 0); RtlSdrNative.setAgcMode(handle, 1) }
    fun setManualGain(tenthsDb: Int) {
        RtlSdrNative.setAgcMode(handle, 0)
        RtlSdrNative.setTunerGainMode(handle, 1)
        RtlSdrNative.setTunerGain(handle, tenthsDb)
    }
    fun setPpm(ppm: Int) = RtlSdrNative.setFreqCorrection(handle, ppm)
    /** 0 = off, 1 = I branch, 2 = Q branch. Needed below ~24 MHz on a V3. */
    fun setDirectSampling(mode: Int) = RtlSdrNative.setDirectSampling(handle, mode)
    /** V3 bias tee (powers an LNA over the coax). Leave off for a plain dipole. */
    fun setBiasTee(on: Boolean) = RtlSdrNative.setBiasTee(handle, if (on) 1 else 0)
    fun resetBuffer() = RtlSdrNative.resetBuffer(handle)

    /** Blocking read of unsigned 8-bit interleaved IQ. Returns bytes read or <0 on error. */
    fun read(buf: ByteArray): Int = RtlSdrNative.readSync(handle, buf, buf.size)

    fun close() {
        if (handle != 0L) { RtlSdrNative.close(handle); handle = 0L }
        connection.close()
    }

    companion object {
        private const val ACTION_PERMISSION = "com.pluone7.rtlsdrtoolkit.USB_PERMISSION"

        // RTL2832U IDs: 0x0bda:0x2832 / 0x2838 (RTL-SDR Blog V3 uses 0x2838).
        fun findDevice(ctx: Context): UsbDevice? {
            val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            return usb.deviceList.values.firstOrNull {
                it.vendorId == 0x0bda && (it.productId == 0x2838 || it.productId == 0x2832)
            }
        }

        fun open(ctx: Context, device: UsbDevice): RtlSdrDevice? {
            val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            val conn = usb.openDevice(device) ?: return null
            val h = RtlSdrNative.open(conn.fileDescriptor)
            if (h == 0L) { conn.close(); return null }
            return RtlSdrDevice(conn, h)
        }

        /** Asks for USB permission (if needed) and calls back on the main thread. */
        fun requestPermission(ctx: Context, device: UsbDevice, onResult: (Boolean) -> Unit) {
            val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            if (usb.hasPermission(device)) { onResult(true); return }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    ctx.unregisterReceiver(this)
                    onResult(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
            }
            val filter = IntentFilter(ACTION_PERMISSION)
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                ctx.registerReceiver(receiver, filter)
            }
            val pi = PendingIntent.getBroadcast(
                ctx, 0,
                Intent(ACTION_PERMISSION).setPackage(ctx.packageName),
                PendingIntent.FLAG_MUTABLE,
            )
            usb.requestPermission(device, pi)
        }
    }
}
