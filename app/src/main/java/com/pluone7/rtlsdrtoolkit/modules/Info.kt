package com.pluone7.rtlsdrtoolkit.modules

import com.pluone7.rtlsdrtoolkit.dsp.Demod

/** One-line plain-language descriptions shown next to modes, bands and presets. */
object Info {
    fun mode(m: Demod) = when (m) {
        Demod.WFM -> "Wide FM: broadcast radio stations, 87.5-108 MHz, music and talk."
        Demod.NFM -> "Narrow FM: marine, ham radio, walkie-talkies, taxis and utilities (12.5/25 kHz channels)."
        Demod.AM -> "AM: aircraft voice, 118-137 MHz. Pilots and air traffic control."
        Demod.USB -> "Upper sideband: ham and shortwave voice. Below 24 MHz needs direct sampling."
        Demod.LSB -> "Lower sideband: ham voice on 80/40 m bands. Below 24 MHz needs direct sampling."
        Demod.CW -> "Morse code (CW): hams and beacons. Decoded text appears below."
        else -> ""
    }

    fun preset(label: String) = when {
        label.startsWith("FM") -> "Broadcast FM radio. Tune with the slider or Auto-lock."
        label.contains("121.5") -> "Aircraft emergency (guard) frequency. Usually silent."
        label.contains("123.45") -> "Air-to-air chat between aircraft, informal."
        label.contains("Marine 16") -> "Marine VHF channel 16: distress, safety and calling for ships."
        label.contains("2m") -> "2 m ham band calling area, amateur radio operators."
        label.contains("ISS") -> "International Space Station and amateur satellites (packet/voice). Add Doppler."
        label.contains("70cm") -> "433 MHz: ham radio and licence-free devices (sensors, remotes)."
        label.contains("PMR") -> "PMR446: licence-free walkie-talkies in many countries."
        else -> ""
    }

    fun band(name: String) = when (name) {
        "FM" -> "Broadcast FM radio stations."
        "Air" -> "Aircraft and air traffic control voice (AM)."
        "NOAA sat" -> "137 MHz weather satellites (NOAA APT, Meteor LRPT)."
        "2m ham" -> "Amateur radio 2 m band, APRS (144.39/144.8) and ISS."
        "Marine" -> "Ship and port VHF channels, plus AIS at 161.975/162.025."
        "TV/DAB III" -> "Band III: digital radio (DAB) and some TV."
        "ISM 433" -> "Licence-free 433 MHz: sensors, remotes, weather stations."
        "UHF TV" -> "UHF television channels (digital TV, 8 MHz wide; cannot be decoded)."
        "GSM900" -> "2G mobile network downlink, 935-960 MHz (used by Airtel, Vi, BSNL and others in India)."
        "GSM1800" -> "2G mobile network downlink, 1805-1880 MHz."
        else -> "Custom range."
    }

    fun sonde(t: String) = when (t) {
        "Auto" -> "Tries every supported sonde type at once."
        "RS41" -> "Vaisala RS41: most common weather balloon sonde worldwide."
        "DFM" -> "Graw DFM-06/09/17: German-made sondes, common in Europe."
        "M10" -> "Meteomodem M10/M10+: French sondes."
        "RS92" -> "Vaisala RS92: older sonde, ID only (no position without GPS ephemeris)."
        else -> ""
    }

    fun sat(mode: String) = when (mode) {
        "AX25" -> "Amateur satellite packet (1200 baud AFSK): ISS/APRS digipeater and cubesat beacons."
        "LRPT" -> "Meteor-M weather satellite digital images at 137.1/137.9 MHz. Record IQ, decode on a PC."
        "DAB" -> "DAB digital radio: checks whether a multiplex (ensemble) is on air."
        else -> ""
    }

    fun voicePreset(k: String) = when (k) {
        "PMR446" -> "16 licence-free walkie-talkie channels around 446 MHz."
        "Marine VHF" -> "Ship channels 156-162 MHz: calling (16), port ops, ship-to-ship."
        "Air (AM)" -> "Common airband frequencies (AM): tower, ground, emergency."
        "Ham 2m/70cm" -> "Amateur radio calling and repeater areas on 2 m and 70 cm."
        else -> ""
    }

    const val GSM = "GSM = 2G mobile network. BCCH carrier: the always-on broadcast channel of a tower. ARFCN: channel number. " +
        "MCC/MNC: country/operator code. LAC: location area. Cell ID: tower sector. BSIC: base-station colour code. " +
        "Only the public broadcast is decoded; calls and SMS are encrypted and never touched."
}
