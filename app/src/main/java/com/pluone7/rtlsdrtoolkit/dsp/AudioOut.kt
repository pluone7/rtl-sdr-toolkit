package com.pluone7.rtlsdrtoolkit.dsp

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/** 48 kHz mono playback. Writes never block the IQ thread: overflow is dropped. */
class AudioOut {
    private val track: AudioTrack
    private var pcm = ShortArray(4096)
    @Volatile var volume = 0.8f

    init {
        val min = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min * 4, 32768))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    fun start() { runCatching { track.play() } }

    fun write(a: FloatArray, n: Int) {
        if (pcm.size < n) pcm = ShortArray(n)
        val v = volume * 32767f
        for (i in 0 until n) pcm[i] = (a[i] * v).coerceIn(-32767f, 32767f).toInt().toShort()
        track.write(pcm, 0, n, AudioTrack.WRITE_NON_BLOCKING)
    }

    fun release() { runCatching { track.stop() }; runCatching { track.release() } }
}
