# PocketKeys MK2 — MIDI controller + instrument + sequencer + DJ

**Current: v2.5 (versionCode 8).** What changed: `CHANGELOG.md`. Engineering report: `docs/STABILIZATION_REPORT.md`. Regression tests: `node tests/run.mjs` (Node 22+ and Chrome). Problems on the phone: ☰ → diagnostics.

**Two modes, switched automatically.** Plug in over USB with the phone's USB mode set to MIDI (or connect the Wi-Fi bridge) and it's in **MIDI mode** (blue): everything you touch goes to FL Studio. Unplug it and it's in **Instrument mode** (orange): the same controls play 59 sampled instruments (piano, guitars, basses, strings, brass, synths…), 10 synth engines, a synth drum kit and your own samples. Tap the mode pill in the bottom-right to force either mode.

**Pages (bottom bar):** PLAY (keys + wheels) · PADS · SOUND (browser, your samples, mic recording) · PATTERN (FL-style step grid + piano roll) · SONG (playlist of pattern clips) · DJ (two decks: waveforms, jog, sync, EQ/filter, hot cues, loops, crossfader) · MIX (channel strips + master FX, or FL CC surface in MIDI mode) · DELIVER (record WAV takes, export .mid for FL, project backup).

**S Pen:** pressure sets velocity, hovering highlights keys and grid cells, and the side button erases in PATTERN and SONG. **3D:** tilt the phone and the metal deck shifts with it (turn it off in setup).

**MIDI fix (v1.1+):** the app only links to the real USB port and retries if it fails. SETUP → MIDI link has *test note* and a live diagnostics log.

Credits: sampled instruments from the FluidR3 GM soundfont by Frank Wen (CC BY 3.0), via gleitz/midi-js-soundfonts.

---

# (MK1 notes below still apply)

## Android app (easiest: USB cable, nothing to install on the PC)

1. Copy **`PocketKeys.apk`** to your phone and open it. Allow "install unknown apps" for your file manager when Android asks.
2. Plug the phone into the PC with a USB **data** cable.
3. On the phone, pull down notifications → tap **"Charging this device via USB"** → choose **MIDI**.
   (To make this permanent: Settings → Developer options → **Default USB configuration → MIDI**.)
4. Open PocketKeys. The screen should show **USB ●** in green.
5. In FL Studio go to Options → MIDI Settings → Input, click your phone's MIDI device and turn on **Enable**. Play.

You don't need loopMIDI or the Python bridge for USB. To use Wi-Fi instead, run the bridge below and enter the PC's IP in **SETUP → wi-fi bridge**.

**Controls:** the 4 coloured encoders are drag-up/down to turn and tap to press. Their labels change per mode:
- KEYS: octave · key (tap = scale on) · scale (tap = snap) · chord (tap = chord on)
- PADS: bank · pad mode · repeat rate (tap = repeat on) · BPM (tap = tap tempo)
- MIX: four MIDI knobs, CC74/71/73/72
- Hold **SHIFT** for BPM · arp rate · arp mode · transpose. SHIFT + KEYS toggles split.

**Rebuild the APK** (Mac/Linux, with JDK 17 and the Android SDK installed): `android/build.sh`.
It keeps its signing key in `android/keystore/`. Keep that file, so future builds install over the old app.

---

## Browser version (any phone, over Wi-Fi)

Phone browser → Wi-Fi or USB → `bridge.py` on your PC → loopMIDI port → **FL Studio**.
The PC serves the same controller as a web page.

```
[ Phone browser ] --WebSocket--> [ bridge.py on PC ] --MIDI--> [ loopMIDI port ] --> [ FL Studio ]
```

## Setup on Windows (about 5 minutes, one time)

1. **Install Python 3.12 or 3.13** from python.org. Tick **"Add python.exe to PATH"** during the install.
2. **Install loopMIDI** (free): https://www.tobias-erichsen.de/software/loopmidi.html
   Open it, type `PocketKeys` in the name box and click **+**. Leave loopMIDI running (it can start with Windows).
3. Copy this whole `pocketkeys-midi` folder to the PC and double-click **`START-WINDOWS.bat`**.
   - The first run installs everything it needs into a local `.venv` folder.
   - When Windows Firewall asks, click **Allow** for **Private networks**.
   - The window shows a URL like `http://192.168.1.20:8000` and a QR code.
4. **Phone:** join the same Wi-Fi as the PC and open that URL, or scan the QR code. When the dot in the top-left turns green you're connected, and it shows the round-trip time in ms.
5. **FL Studio:** go to Options → MIDI Settings → Input, click **PocketKeys** (the loopMIDI port) and turn on **Enable**.
   Select an instrument in the Channel Rack and play.

### Optional: the FL script, for the transport buttons
The MIX tab has buttons for Play, Stop, Rec, Rewind/FF, Pattern/Song, Metronome, Undo, previous/next channel and previous/next pattern.
To make them control FL:
- Copy `fl_script\device_PocketKeys.py` to
  `Documents\Image-Line\FL Studio\Settings\Hardware\PocketKeys\device_PocketKeys.py` (create the `PocketKeys` folder).
- Restart FL. In MIDI Settings → Input, select the port, then set **Controller type** to **PocketKeys (user)**.

Notes, wheels, sustain, XY and faders still pass straight through to FL, so **right-click any knob → Link to controller → move a fader** still works.

## Lower latency, and tilt
- **USB cable (Android, lowest latency):** turn on USB debugging, then run `adb reverse tcp:8000 tcp:8000` and open `http://localhost:8000` on the phone.
- **Tilt and keep-screen-awake** need a secure page. Use the USB method above, or run **`START-WINDOWS-HTTPS.bat`** and open the `https://` address. Accept the certificate warning once.
- **iPhone full screen:** in Safari, tap Share → **Add to Home Screen**, then open it from the home screen.
- Use 5 GHz Wi-Fi, or the PC's mobile hotspot, for the steadiest timing.

## Features

| Area | What you get |
|---|---|
| **Keys** | Multi-touch piano, 7–36 visible keys, octave shift, transpose ±24, glissando (slide across keys), velocity from touch position or finger pressure or fixed, 3 velocity curves |
| **Expression** | Pitch wheel that springs back, mod wheel, sustain (CC64), slide up on a held key to send aftertouch / CC1 / CC11 / CC74 |
| **Split** | Two stacked keyboards, each with its own octave and MIDI channel (bass and lead at once) |
| **Scale** | 18 scales (Major/Minor, modes, pentatonics, Blues, Phrygian Dominant, Hungarian, Japanese…). Three ways to use them: highlight the scale keys, **snap** so out-of-scale keys can't play a wrong note, or a **scale strip** layout that shows only in-scale notes |
| **Chords** | One-finger chords: auto chords that follow the scale (triads, 7ths, 9ths) plus 18 fixed types, inversions, and strum |
| **Arp** | Up / Down / Up-Down / Random / As-played / Chord stabs, rates 1/4–1/32 including triplets, 1–4 octaves, gate, swing, BPM with tap tempo, works with latch |
| **Latch** | Notes or arps keep playing after you lift your fingers. The next fresh press replaces them |
| **Pads** | 4×4 MPC-style pads with 4 banks. **Drum** mode (GM names, own channel), **Scale** mode (melodic pads), **Chord** mode (I–VII chord pads in your key). **Note repeat** at any rate (slide your finger to change velocity while it repeats), Full Level |
| **Mix** | XY pad (2 CCs, optional spring to centre), 8 faders with assignable CCs, transport, program change |
| **Tilt** | Roll → pitch bend or a CC, forward/back tilt → a CC, adjustable range, re-centre |
| **Safety** | PANIC button. If the phone disconnects or the screen locks, every note and the sustain are released automatically |
| **Other** | Phone-speaker monitor synth, 6 preset slots, haptics, FL-style octave naming (middle C = C5), multiple phones at once |

## Default MIDI map
| Control | Message |
|---|---|
| Keys | Note on/off, main channel (default 1) |
| Drum pads | Notes 36–51 (bank A), channel 10 |
| Pitch / Mod / Sustain | Pitch bend / CC1 / CC64 |
| XY pad | CC12 (X), CC13 (Y) |
| Faders 1–8 | CC20–27 |
| Tilt | Pitch bend (roll), CC15 (pitch) |
| Transport | CC102–113 (used by the FL script) |

You can change all of these in ⚙ settings, except transport.

## Troubleshooting
- **"No virtual MIDI port found"**: loopMIDI isn't running or has no port. Add one and run the bridge again.
- **Phone can't open the page**: the phone and PC must be on the same network. Allow Python in Windows Firewall (Private), and turn off "AP/client isolation" on guest Wi-Fi.
- **Connected but FL hears nothing**: the port isn't enabled in FL's MIDI Settings, or another channel is selected in the Channel Rack.
- **Quick test without FL**: `START-WINDOWS.bat --port "GS Wavetable"` plays the phone through Windows' built-in synth.
- **See every message**: `START-WINDOWS.bat -v`.
- **Mac/Linux**: `pip install -r requirements.txt && python3 bridge.py`. It creates a virtual "PocketKeys" port, so no loopMIDI is needed.
