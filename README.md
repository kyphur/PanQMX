# PanQMX

A panadapter, CW skimmer and FT8/FT4 station for the **QRP Labs QMX**, running on an Android tablet over a single USB cable.

The QMX streams I/Q audio over USB. PanQMX uses that stream to show the band as a 3D or 2D spectrum with a waterfall. It also decodes CW and FT8/FT4 and controls the radio over CAT: frequency, mode and IQ mode. No PC is needed.

> **Status:** early development (v0.5). Receive features are tested on air. **FT8/FT4 transmit has not yet been tested on air.** See [Transmit safety](#transmit-safety).

Developed and tested on a Samsung Galaxy Tab S9 (SM-X710) with a QMX.

<p align="center"><img src="docs/screenshot-ft8.png" width="420" alt="PanQMX in FT8 mode on 40 m: 0-3000 Hz waterfall with decoded callsigns on their traces, Tx1-Tx6 buttons and the decode list"></p>
<p align="center"><em>FT8 on 40 m: 20 stations decoded in one slot, callsigns drawn on their traces.</em></p>

---

## Features

### Panadapter
- Live spectrum of the QMX I/Q stream: up to 48 kHz wide, shown as a 3D view, a 2D view, or 3D plus waterfall.
- Dark theme throughout, with bright, high-contrast text.
- **Tuning:**
  - Tap or drag on the display to tune.
  - Pinch to zoom.
  - Tap a digit of the frequency readout to set or step it.
  - Band buttons from 160 m up.
- **Follows the radio:** reads the active VFO (A or B) over CAT and tracks it.
- **Mode drop-down:** tap the mode chip to pick LSB, USB, CW, AM or DIGI, sent to the radio over CAT.
- **Band-plan bar:** US FCC segments for your licence class, an out-of-band warning, and FT8/FT4 markers.
- **Spot tags:** spots from DX Summit, POTA and WWFF are drawn on the display. Tap a tag to tune to it.
- **Display tools:** a peak-hold line, automatic I/Q balance and spur hiding.
- **Speaker:** the **Speaker** button plays the signal you are tuned to on the tablet's own speaker. CW is played through a narrow filter at your CW pitch, and SSB on the correct sideband. The volume levels itself. For safety, the sound only ever goes to the built-in speaker, never back to the radio over USB, and it is muted while the radio transmits.

### IQ mode control
- Turns the QMX's IQ mode on over CAT when the app connects.
- Optionally turns it off when you leave the app, so the radio is ready for WSJT-X on a PC.
- If IQ mode is off, a note at the top of the screen says so. Tap it to turn IQ mode on.

### CW skimmer
- Decodes up to 8 CW signals within ±2 kHz of the dial at once, one line per signal.
- Each line shows the frequency, a *possible* callsign picked out of the text, and the speed in WPM.
- Tap a line to tune to that signal. Long-press to clear the lines.
- Rejects key clicks and the skirts of strong signals, so junk channels are not shown.
- Learns each sender's own spacing between letters and words, so CW from operators who run their letters close together still copies cleanly.
- Amber diamonds on the spectrum mark the signals being decoded.

### FT8 / FT4
- Decodes FT8 and FT4 on the tablet using [ft8_lib](https://github.com/kgoba/ft8_lib). FT4 is chosen automatically on FT4 dial frequencies.
- **Timing:**
  - Decodes use the audio capture timestamps.
  - Timing is corrected automatically so that DT stays near zero.
  - Station SNR is reported WSJT-X style.
- **WSJT-X style Wide Graph:**
  - A single 0–3000 Hz waterfall with the decoded callsigns drawn on their traces.
  - CQ calls are shown in green, and calls to you in red.
  - Tap a clear spot to set your transmit frequency.
- **Standard messages, Tx1–Tx6, as in WSJT-X:**
  - Tap a decoded line to answer that station. PanQMX fills in the messages and picks the next one and the opposite time slot.
- **Auto-sequencing:** steps through a whole QSO by itself (CQ → grid → report → R+report → RR73 → 73), answering the strongest caller to your CQ. Turn it on with **Auto** in the TX row.
- **Band activity / My QSOs** windows, as in WSJT-X, and UTC and local clocks in the top bar.
- **ADIF log:** each completed QSO is saved and copied to `Download/PanQMX/PanQMX_log.adi`, ready to import into your logging program.
- **Transmit (experimental):** the tones are sent through the QMX's own `TA` command in DIGI mode, so no audio cable is used.

---

## Requirements

- **Radio:** a QRP Labs QMX with firmware that supports IQ mode and the `Q9`/`TA` CAT commands.
- **Tablet:**
  - Android 13 or newer (API 33+), a 64-bit ARM device (arm64-v8a), with USB host (OTG) support and OpenGL ES 3.0.
  - Tested on a Galaxy Tab S9.
- **Cable:** one USB cable from the tablet to the QMX. The QMX appears as a USB sound card plus a serial CAT port.

## Installing

1. Download the APK from the [Releases](../../releases) page, or build it yourself (see below).
2. Allow installs from unknown sources on the tablet, then open the APK.
3. Connect the QMX by USB. When Android asks for permission to use the device and the microphone, allow both.

## Getting started

1. Connect the QMX and open PanQMX. The status at the top shows **QMX connected** when both audio and CAT are working.
2. If it says **IQ mode is OFF**, tap that note.
3. Open **Settings** and set:
   - your licence class for the band-plan bar
   - your callsign and 4-character grid square (needed for FT8/FT4 transmit)
   - the CW pitch to match the QMX sidetone (default 600 Hz)
4. **CW decode:** tap **CW decode** in the top bar.
5. **Listen:** tap **Speaker** to hear the signal on the tablet speaker.
6. **FT8:**
   1. Pick a band and put the QMX in DIGI mode (tap the mode chip).
   2. Tap **FT8**. Decodes appear after the first full 15-second slot.
7. **No radio?** Turn on **Demo signals** in Settings to see the app work with simulated stations.

## Transmit safety

FT8/FT4 transmit is new and **has not yet been tested on air**. Test it into a dummy load first.

- Nothing is sent unless **Allow transmit** is on in Settings **and** the **TX** button is on.
- TX is always **off** when the app starts.
- **STOP** keys the radio down immediately.
- Transmission stops by itself after 8 tries of the same message.
- Transmit only works with the QMX in DIGI mode.
- The app sends a CAT timeout to the QMX before keying. If the app or the USB link fails during a transmission, the radio drops back to receive by itself.
- The app never sends the QMX's `MD8` (SWR sweep) command, because that command transmits.

You are responsible for operating within your licence privileges.

## Building from source

Requires Android Studio (or its bundled JDK), the Android SDK, and the NDK. Gradle installs the NDK and CMake 3.22.1 automatically.

```sh
git clone https://github.com/kyphur/PanQMX.git
cd PanQMX
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

On Windows, if `java` is not on your path, point `JAVA_HOME` at Android Studio's bundled runtime first, for example `C:\Program Files\Android\Android Studio\jbr`.

### Code layout

| Path | What it does |
|------|--------------|
| `app/src/main/java/org/ham/qmxpan/MainActivity.java` | Screen layout, buttons, settings panel |
| `AudioIqSource.java`, `DemoIqSource.java` | I/Q input from the QMX, or simulated signals |
| `SpectrumEngine.java`, `Fft.java` | FFT and signal processing; feeds the decoders |
| `PanRenderer.java`, `SpectrumView.java`, `OverlayView.java` | 3D/2D spectrum, waterfall and overlays (OpenGL ES 3) |
| `CatPort.java`, `RadioController.java`, `RadioState.java` | USB serial CAT link to the QMX; frequency, mode, IQ and transmit |
| `CwDecoder.java`, `CwSkimmer.java`, `CallGuess.java` | CW decoding of up to 8 signals and callsign picking |
| `AudioMonitor.java` | Speaker: demodulates CW/SSB from the I/Q stream for the tablet speaker |
| `FtxDecoder.java`, `FtxQso.java`, `FtxWaterfallView.java` | FT8/FT4 receive, Tx1–Tx6 messages, auto-sequencing and timing, Wide Graph |
| `AdifLog.java` | ADIF log of completed QSOs |
| `BandPlan.java`, `SpotFetcher.java` | US band plan; DX Summit, POTA and WWFF spots |
| `app/src/main/cpp/` | JNI wrapper around ft8_lib |

## Roadmap

- [ ] On-air FT8/FT4 transmit test
- [x] Automatic sequencing through a QSO (as in WSJT-X)
- [ ] Editable transmit messages
- [x] ADIF logging
- [x] Receiver audio on the tablet speaker
- [ ] More screenshots (panadapter, CW skimmer)

## Credits

- **[ft8_lib](https://github.com/kgoba/ft8_lib)** by Kārlis Goba, MIT licence: the FT8/FT4 encoder and decoder. Its licence is in `app/src/main/cpp/ft8_lib/LICENSE`.
- **QRP Labs** for the QMX and its published CAT command reference.
- Spot data from [DX Summit](https://www.dxsummit.fi/), [POTA](https://pota.app/) and [WWFF](https://wwff.co/).

## Licence

PanQMX is free and open source under the [MIT licence](LICENSE): anyone may use, copy, change and share it, including in their own projects, as long as the copyright notice is kept. It comes with no warranty.

The bundled ft8_lib keeps its own MIT licence (`app/src/main/cpp/ft8_lib/LICENSE`).

73 de N4IEE
