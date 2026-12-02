# Stabilization report: v2.4 → v2.5 (versionCode 7 → 8)

Session date: 2026-12-02. Scope: Stage 0 (audit) and Stage 1 (critical stabilization) of the master spec. No rewrite, no storage migration, no USB/MIDI timing changes.

## 1. What was inspected
- `index.html` (1820 lines): page switching, audio graph, sampler voice path, recorder tap, note router and panic.
- `bridge.py`, `README.md`, `android/build.sh` and the manifest. `MainActivity.java` was read in the earlier session and is unchanged here.
- Source samples: peak and RMS of the shipped MP3s, plus a comparison against the original FluidR3 / midi-js MP3s.
- Git: the folder was not a repository. I created one with a baseline commit `4999d9a` ("Baseline v2.4") and the working branch `stabilize-v2.5`. `.gitignore` excludes `android/keystore/`, `*.jks`, the APKs and build output. **The keystore was not committed, moved or regenerated.**
- Tests: there were no automated tests in the repo. Earlier checks were ad-hoc scripts, so I added `tests/`.

## 2. Problems found, how they were reproduced, and their status

| # | Problem | Reproduction / evidence | Root cause | Status |
|---|---|---|---|---|
| 1 | **Workspace flicker** | `tests/selftest.js` → "workspace switch: no half-built frame". It fails on all 8 transitions in the v2.4 baseline. | `renderPage()` made the new page visible right away but built its contents one `requestAnimationFrame` later. Pages that rebuild their DOM (DJ, MIX, DELIVER, SONG tools) could paint one frame empty or stale. The DJ canvas also stayed blank until the next 30 ms loop tick. | **Confirmed and fixed.** Showing and building now happen in the same frame, and the DJ lanes paint as soon as the canvas is created. |
| 2 | **Distortion in the master chain** | Selftest "master chain: drive 0 is linear": a 375 Hz sine at 0.35 into the master gave **−39.5 dB THD** on v2.4. | With `drive = 0`, the master WaveShaper still applied `tanh(x)/tanh(1)`. That is a soft clipper that is always on, gives about +2.4 dB of small-signal gain, and hard-clips any input above ±1. It saturated every sound and grew worse with chords and reverb. | **Confirmed and fixed.** Drive 0 now has no curve at all (bit-exact pass-through); the selftest measures **−101 dB THD**. Above 0, saturation fades in. A +2 dB pre-limiter gain keeps the overall level close to v2.4. The limiter now has a −3 dB threshold, 4 dB knee and 3 ms attack. |
| 3 | **Lossy, dull default samples** | The shipped 40 kbps mono MP3 differs from the source MP3 by **−25.6 dB** (residual energy, C4 piano). The originals are 64 kbps and carry almost nothing above 8 kHz (−70 dB). The shipped sources peak at −15 to −23 dBFS, so they are **not clipped**. | The midi-js FluidR3 renders are low-bandwidth to begin with, and the 40 kbps re-encode adds audible coding noise. | **Suspected contributor, not changed tonight** (the spec says no asset swap without a listening comparison). See §6. |
| 4 | Recorder tap ran all the time | Selftest "recording captures audio": in v2.4 the `ScriptProcessor` fired 4 callbacks in 400 ms while idle; v2.5 fires 0. | `CAP.tap()` connected a 4096-frame ScriptProcessor to the master output when the app started. It runs on the UI thread. | **Fixed.** It is connected only while recording, and recording still captures audio (tested). |
| 5 | No fault containment | A page that threw an error left a blank workspace, and the error was never recorded. | No error boundaries. | **Fixed for pages.** Each page renders behind `renderSafe()`. On failure it shows a "retry / details" panel, and the other pages keep working. Fault injection is tested. Added global error and promise-rejection logging to `pk2.diag` (local only, 40 entries) and a **Diagnostics** entry in the ☰ quick menu. `FEAT` tracks page health (ok / failed / disabled after 3 failures in a row). |

The polyphony check passes on both builds: a 10-note piano chord at velocity 127 peaks at 0.52 at the output, below the 1.0 ceiling. So stacking voices is **not** what clips sampled instruments at default settings. The always-on tanh stage was.

Note on level: soft passages are about 2 dB quieter than v2.4, and loud chords are a little louder (0.52 vs 0.43 peak), because the old curve was squashing them. That is intended: the master is now linear.

## 3. Files changed
- `index.html`
  - Added `renderPage` / `renderSafe` / `PAGE_RENDER`.
  - Added `driveCurve()`; changed `applyFx` drive handling, the limiter settings and the `E.mIn` gain.
  - Changed `CAP.tap/plug/start/stop`.
  - Added the DIAG/FEAT block, `diagSheet()`, the quick-menu Diagnostics button, the `.pgerr` and `.diaglog` CSS, and the immediate DJ draw.
- New: `tests/selftest.js`, `tests/run.mjs`, `docs/*.md`, `CHANGELOG.md`, `.gitignore`.
- Unchanged: `MainActivity.java`, the manifest, `build.sh`, `bridge.py`, `sounds/`, the FL script, all `pk2.*` storage keys and the IndexedDB schema. The only new storage key is `pk2.diag`.

## 4. Tests and results
Run with `node tests/run.mjs` (Node 22+ and Chrome; no npm packages needed). It loads the real `index.html` at 891×411 in headless Chrome.

```
v2.5:            ALL PASSED (14 checks)
v2.4 baseline:   3 FAILED  (flicker, master THD, fault isolation absent)
```
Checks:
- boot
- all 8 pages in instrument mode and in MIDI mode, with no horizontal overflow
- no half-built frame on page switch
- audio continuity across every page switch while the sequencer and a note are playing
- master THD
- 10-note headroom
- MIDI bytes, note ref-counting and panic, on all 16 channels
- panic clears voices
- WAV recording
- settings round-trip
- DJ fault injection
- no unexpected errors

The raw before/after numbers are in `tests/out/*.json` (git-ignored).

## 5. Build
- `VERSION_CODE=8 VERSION_NAME=2.5 android/build.sh` → `PocketKeys.apk` (16.9 MB): `com.pocketkeys.midi`, versionCode 8, minSdk 23, targetSdk 34.
- Signing certificate SHA-256 `d6d1c2ea…8d087dc`, identical to the earlier releases, so it installs over v2.4 with no uninstall. **Verified on the Android 14 emulator (AVD pk34):** `adb install -r` upgraded versionCode 7 to 8 in place (app data kept). The app launched, booted to the PLAY page and logged no FATAL exceptions.
- The release dex contains no `setWebContentsDebuggingEnabled`.

## 6. Still needs the physical S25 Ultra
- **Listening test:** is the distortion gone on the phone speaker, wired headphones and Bluetooth? The master-chain fix is measured; how it sounds on the phone is not verified.
- Workspace switching should look flicker-free on the 120 Hz panel. Here it is verified by frame logic in Chrome, not on the device.
- USB MIDI to FL Studio, the v2.4 DJ audio fix on real hardware, haptics, and the FL transport script. These are all still unverified on hardware and were not touched this session.

## 7. Recommended next tasks (in order)
1. **Phone check of v2.5:** play piano and guitar chords, switch pages while the sequencer runs, and load a DJ track. If anything goes wrong, open ☰ → Diagnostics and send the log.
2. **Sample upgrade, as a separate reviewed change.** Render the FluidR3 SF2 directly (with fluidsynth) to full-bandwidth 44.1 kHz files, then encode at about 96 kbps mono, or Opus if WebView decoding is confirmed. Do a blind A/B against the current set and keep the current set as a fallback. Expected size is about 35–45 MB. It could ship as an optional "HQ pack" to keep the base APK small.
3. Versioned project schema with migration and backup-before-migrate (Stage 2, see `ARCHITECTURE_PLAN.md`).
4. Onboarding tour (see `ONBOARDING_PLAN.md`).

Do not call this build "fully stabilized": items in §6 still need the real device.
