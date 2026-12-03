package com.pluone7.rtlsdrtoolkit.dsp

import com.pluone7.rtlsdrtoolkit.usb.RtlSdrDevice
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Reads IQ on a background thread, averages FFT frames and reports them. */
class SpectrumEngine(
    private val device: RtlSdrDevice,
    val fftSize: Int = 1024,
    private val onFrame: (FloatArray) -> Unit,
    private val onError: (String) -> Unit,
    /** Optional raw IQ tap (e.g. ADS-B decoder). Called on the read thread. */
    private val onRaw: ((ByteArray, Int) -> Unit)? = null,
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    @Volatile private var recorder: OutputStream? = null
    @Volatile var recordedBytes: Long = 0; private set

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread({ loop() }, "sdr-read").also { it.start() }
    }

    fun stop() {
        running.set(false)
        thread?.join(1500)
        thread = null
        stopRecording()
    }

    /** Raw unsigned 8-bit IQ (.cu8), the format rtl_sdr and most tools understand. */
    fun startRecording(out: OutputStream) { recordedBytes = 0; recorder = out }
    fun stopRecording() { recorder?.let { runCatching { it.flush(); it.close() } }; recorder = null }

    private fun loop() {
        val chunk = ByteArray(fftSize * 2 * 16)
        val fft = Fft(fftSize)
        val db = FloatArray(fftSize)
        val acc = FloatArray(fftSize)
        device.resetBuffer()
        while (running.get()) {
            val n = device.read(chunk)
            if (n < 0) { onError("USB read failed ($n). Dongle unplugged?"); break }
            recorder?.let { r ->
                try { r.write(chunk, 0, n); recordedBytes += n }
                catch (e: Exception) { recorder = null; onError("Recording stopped: ${e.message}") }
            }
            onRaw?.invoke(chunk, n)
            val frames = n / (fftSize * 2)
            if (frames == 0) continue
            acc.fill(0f)
            for (f in 0 until frames) {
                fft.powerDb(chunk, f * fftSize * 2, db)
                for (i in 0 until fftSize) acc[i] += db[i]
            }
            for (i in 0 until fftSize) acc[i] /= frames
            onFrame(acc.copyOf())
        }
        running.set(false)
    }
}
