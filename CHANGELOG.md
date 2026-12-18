# Release notes

## Unreleased (since v0.5)

### New
- **Speaker button** (2026-12-17): plays the received signal on the tablet's own speaker, so you can listen while the QMX's audio goes to the app over USB.
  - The audio is demodulated from the I/Q stream: CW is played through a narrow filter at your CW pitch, and SSB through a voice-width filter on the correct sideband.
  - Automatic level control keeps the volume steady.
  - Safety: playback is locked to the built-in speaker. If Android tries to send it anywhere else (for example back to the radio over USB), it is muted. It is also muted while the radio is transmitting.
  - The setting is remembered between sessions.
- **FT8/FT4 auto-sequencing** (2026-12-11): CQ → grid → report → R+report → RR73 → 73, as in WSJT-X.
  - When you call CQ, it answers the strongest caller, and it stops when the QSO is complete.
  - An early decode pass just before the end of each slot lets replies go out in the very next slot.
  - The **Auto: On/Off** button is in the TX row and in Settings.
- **ADIF log** (2026-12-11): a QSO is logged when RR73 or 73 is sent or received. The log is copied to `Download/PanQMX/PanQMX_log.adi`.
- **FT panel** (2026-12-11): WSJT-X style **Band activity** and **My QSOs** windows; a shorter, slower FT waterfall; UTC and local clocks in the top bar.
- **Demo mode:** a simulated station, K5DMO, answers your CQ or your reply to its CQ. In demo mode the TX label reads "radio not keyed".

### Improved
- **CW decoder learns each sender's letter spacing.** Many operators leave shorter gaps between letters than the textbook 3 dots. Those used to run letters together into garbage. The decoder now learns each station's own gap between letters and words, so it copies hand-sent and bug-sent CW much better.

## v0.5: FT8/FT4 (2026-12-09)

### New
- **FT8/FT4 decoder** built on ft8_lib, running natively on the tablet:
  - FT4 is chosen automatically on FT4 dial frequencies.
  - Each decode takes about 35 ms per slot.
- **Accurate timing:**
  - Audio capture timestamps are used for timing, and DT is corrected automatically toward zero.
  - SNR is reported WSJT-X style.
- **Wide Graph:** with FT8/FT4 on, the display becomes a single 0–3000 Hz waterfall.
  - Decoded callsigns are drawn on their traces: CQ in green, calls to you in red.
  - Tap a clear spot to set your transmit frequency.
- **Transmit, step 1 (experimental, not yet tested on air):**
  - Callsign and grid in Settings.
  - The six standard messages, Tx1–Tx6, as in WSJT-X.
  - Tap a decoded line to answer that station.
  - Calling CQ, with a choice of time slot.
  - Tones are sent through the QMX's `TA` CAT command, with no audio cable.
  - Safety: transmit needs **Allow transmit** in Settings plus the **TX** button, and TX is off at start. There is a STOP button, a limit of 8 repeats, and a CAT timeout on the radio.

### Measured on air
- 40 m FT8: about 20–23 decodes per slot, down to −17 dB SNR.
- DT settled near 0.

## v0.4: CW and radio control (2026-12-09)

### New
- **CW skimmer:** decodes up to 8 signals within ±2 kHz of the dial, one line per signal.
  - Each line shows the frequency, a possible callsign, and the speed in WPM.
  - Tap a line to tune to it. Long-press to clear.
  - Key clicks and the skirts of strong signals are rejected.
- **Mode drop-down:** tap the mode chip to pick LSB, USB, CW, AM or DIGI, sent over CAT.
- **IQ mode over CAT:** IQ mode is turned on when the app connects and, optionally, off when you leave the app, ready for WSJT-X.

### Fixed
- In CW mode the display was offset by the sidetone pitch. The QMX shifts its I/Q centre by the CW pitch, and the app now does the same (the pitch is set in Settings).

## v0.3: Tuning and spots (2026-12-09)

### New
- App icon.
- Pinch to zoom; landscape layout.
- Tap a digit of the frequency readout to set it (0–9) or step it.
- Spot tags from DX Summit, POTA and WWFF. Tap a tag to tune to it.
- Peak-hold line on the 2D spectrum.
- Band-plan bar: US FCC segments by licence class, an out-of-band warning, and FT8/FT4 markers.
- Follows the active VFO (A or B).

## v0.2: Panadapter (2026-12-09)

### New
- Dark theme, 3D spectrum and waterfall.
- Tap or drag to tune over CAT; band buttons.
- Demo mode with simulated signals (no radio needed).

## v0.1: Hardware test (2026-12-09)

### New
- First test app:
  - detects the QMX on USB
  - checks the stereo I/Q stream
  - reads the frequency over CAT
  - shows a live spectrum
