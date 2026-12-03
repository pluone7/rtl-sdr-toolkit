package com.pluone7.rtlsdrtoolkit.usb

/** Thin JNI wrapper over the vendored librtlsdr (RTL-SDR Blog fork). */
internal object RtlSdrNative {
    init { System.loadLibrary("rtlsdr_jni") }

    external fun open(fd: Int): Long
    external fun close(h: Long)
    external fun setCenterFreq(h: Long, hz: Long): Int
    external fun getCenterFreq(h: Long): Long
    external fun setSampleRate(h: Long, sr: Int): Int
    external fun setTunerGainMode(h: Long, manual: Int): Int
    external fun setTunerGain(h: Long, tenthsDb: Int): Int
    external fun setAgcMode(h: Long, on: Int): Int
    external fun setFreqCorrection(h: Long, ppm: Int): Int
    external fun setDirectSampling(h: Long, mode: Int): Int
    external fun setBiasTee(h: Long, on: Int): Int
    external fun getTunerType(h: Long): Int
    external fun getTunerGains(h: Long): IntArray
    external fun resetBuffer(h: Long): Int
    external fun readSync(h: Long, buf: ByteArray, len: Int): Int
}
