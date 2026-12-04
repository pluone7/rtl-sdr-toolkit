# RTL-SDR Toolkit

Android app for the RTL-SDR Blog V3 (USB OTG). GPL-2.0-or-later (links librtlsdr).

## Tabs
| Tab | What it does | Status |
|---|---|---|
| Spectrum | Live spectrum + waterfall, IQ recording (.cu8), CSV export, scheduled recording | compiles |
| Radio | WFM / NFM / AM / USB / LSB / CW with audio, squelch, Morse decoder | compiles, untested on hardware |
| Scanner | Band sweeps (FM, air, marine, TV/DAB III, ham, ISM, GSM, custom), peak list, CSV | compiles, untested |
| ADS-B | 1090 MHz aircraft decoder, list + position plot, CSV | decoder logic checked in simulation |
| APRS | 1200-baud AFSK / AX.25 packets, position parsing (incl. Mic-E) | chain checked in simulation |
| AIS | Ship positions and names, both AIS channels | chain checked in simulation |
| Weather sat | NOAA APT image (137 MHz) | compiles, untested |
| Radiosonde | Vaisala RS41 (with self-calibrating Reed-Solomon repair), Graw DFM and Meteomodem M10 tracking (400-406 MHz) | built from community spec, RS codec tested in simulation, untested on a real sonde |
| GSM | Carrier survey (ARFCN, FCCH-confirmed carriers, alerts, coverage map + KML) plus cell identity decode (BSIC, MCC, MNC, LAC, Cell ID) from the public broadcast channel | compiles; identity decoder validated only in a Python simulation (18/18), untested on air |
| Logger | Power over time, H-line integration, meteor/solar event count, GPS heatmap, KML, citizen-science CSV | compiles, untested |
| Direction | Compass-tagged signal strength, polar plot, strongest bearing | compiles, untested |
| ISM 433 | OOK pulse analyser for your own sensors | compiles, untested |

## Not implemented (and why)
- GSM call and SMS content: out of scope by design (encrypted, private).
- DMR / D-STAR voice: requires the proprietary AMBE vocoder.
- Amateur satellite telemetry: protocols vary per satellite; APRS from the ISS works in the APRS tab at 145.825 MHz.
- DAB/TV decoding: the Scanner finds and labels channels only.
- Meteor-M LRPT images (digital QPSK), RS92 / M10 / DFM radiosondes.


## Added later
- Sat/DAB tab: amateur-satellite AX.25, Meteor LRPT IQ recording helper, DAB ensemble presence check.
- DMR tab: burst/sync detection only (base/mobile, voice/data, experimental colour code). No voice (proprietary AMBE+2 vocoder), no talkgroup/radio IDs.
- DFM and M10 sonde decoders follow the community frame descriptions (rs1729/RS); untested on real signals.

## Still not implemented
- RS92 sondes, DMR voice, TV (DVB-T needs 8 MHz bandwidth; RTL-SDR tops out near 2.4 MHz), DAB audio, Meteor LRPT image decode, GSM traffic/SMS.
