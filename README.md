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
| Radiosonde | Vaisala RS41 tracking (400-406 MHz) | built from community spec, untested |
| GSM | Carrier survey: ARFCN list, FCCH-confirmed broadcast carriers, alerts, GPS coverage map + KML, cell log | compiles, untested |
| Logger | Power over time, H-line integration, meteor/solar event count, GPS heatmap, KML, citizen-science CSV | compiles, untested |
| Direction | Compass-tagged signal strength, polar plot, strongest bearing | compiles, untested |
| ISM 433 | OOK pulse analyser for your own sensors | compiles, untested |

## Not implemented (and why)
- GSM cell identity (MCC/MNC/LAC/Cell ID): needs full GMSK burst decoding; call and SMS content is out of scope by design.
- DMR / D-STAR voice: requires the proprietary AMBE vocoder.
- Amateur satellite telemetry: protocols vary per satellite; APRS from the ISS works in the APRS tab at 145.825 MHz.
- DAB/TV decoding: the Scanner finds and labels channels only.
- Meteor-M LRPT images (digital QPSK), RS92 / M10 / DFM radiosondes.
- Reed-Solomon error correction for radiosonde frames.
