# Decisions

## 1. RTL-SDR driver: reuse librtlsdr via the Android NDK
- Use the upstream librtlsdr C library (Osmocom) and libusb, built through the NDK.
- Reason: it already handles the RTL2832U and R820T/R828D tuners, which the RTL-SDR Blog V3 uses. Writing a Kotlin driver from memory without hardware to test is the bigger risk.
- Consequence: the project is licensed GPL-2.0-or-later, because librtlsdr is GPL-2.0.
- Open item: the V3 uses an R828D tuner. Verify librtlsdr's R828D support when the first build runs on hardware.

## 2. Scope and order
- Phase 1 (core) first, then Phase 2 (ADS-B and mapped tracking) to prove the pipeline end to end.
- GSM cell scanning stays broadcast-info only (see README). No call or SMS content, no encryption breaking, no tracking of individuals.

## 3. Build
- Built on Bitrise, since the sandbox cannot reach Maven or Google servers.
- The project uses Gradle without a wrapper for now; Bitrise supplies the Gradle version.
