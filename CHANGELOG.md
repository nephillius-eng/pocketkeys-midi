# Changelog

## v2.5.2 (versionCode 10): typing fix
- Fixed: the on-screen keyboard opened and closed straight away when typing the PC's IP in SETUP. The USB status refresh rebuilt the field every second; it now waits while you type. Enter saves the IP and connects.
- The page no longer re-renders behind you while the keyboard is open. The IP box opens a number keyboard.

## v2.5.1 (versionCode 9): Wi-Fi bridge fix
- Fixed: the Android app could not connect to the Wi-Fi bridge (`bridge.py`). Android blocked the plain `ws://` connection from the app's secure page ("Mixed Content"), so the app stayed in instrument mode. Verified on a Windows 11 PC: notes, note-offs and CCs arrive on the loopMIDI port.
- Unchanged: USB MIDI, audio, storage keys and signing key.

## v2.5 (versionCode 8) — stabilization
- Fixed: a flicker when switching workspaces. The new page now appears only once it is built, in the same frame. The DJ lanes paint immediately.
- Fixed: the master bus always ran a tanh soft-clipper, even with drive at 0. This added about −40 dB of harmonic distortion at normal levels. Drive 0 is now a clean pass-through, the limiter is gentler, and the level is matched (+2 dB).
- Changed: the WAV recorder tap only runs while recording. It used to run all the time on the UI thread.
- New: each page is protected by a fault boundary. A page that crashes shows retry/details, and the other pages keep working.
- New: a local diagnostics log in ☰ quick menu → diagnostics (stored in `pk2.diag`, never sent anywhere).
- New: an automated regression suite, `node tests/run.mjs`, run in headless Chrome.
- Unchanged: USB MIDI, the native shell, storage keys, samples, the FL script, the bridge and the signing key.

## v2.4 (versionCode 7)
- DJ decks rebuilt on media-element streaming. Recorder-style DJ screen.
