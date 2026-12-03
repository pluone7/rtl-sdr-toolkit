package com.pluone7.rtlsdrtoolkit.adsb

data class Aircraft(
    val icao: Int,
    var callsign: String = "",
    var altitudeFt: Int? = null,
    var speedKt: Double? = null,
    var headingDeg: Double? = null,
    var vRateFpm: Int? = null,
    var lat: Double? = null,
    var lon: Double? = null,
    var messages: Int = 0,
    var lastSeenMs: Long = 0,
) {
    val icaoHex: String get() = "%06X".format(icao)
    // CPR state (not shown in UI)
    internal var evenLat = 0; internal var evenLon = 0; internal var evenTime = 0L
    internal var oddLat = 0; internal var oddLon = 0; internal var oddTime = 0L
}
