# Modularization plan (Stage 2): incremental and fault-isolated

Goal: split `index.html` (one file, about 1,850 lines) into modules **without** breaking the shared web app that both `bridge.py` and the APK serve, and **without** a big-bang rewrite. Every step below has to leave a buildable app that passes `node tests/run.mjs`.

## Constraint: one artifact, two hosts
The APK loads `assets/index.html` from `appassets.androidplatform.net`, and `bridge.py` serves `/` from disk. So the plan is:
- Source moves to `app/**/*.js` (plain ES modules, no framework).
- A tiny build step, `tools/bundle.mjs` (Node, no dependencies), concatenates the modules in a fixed order and inlines them into `index.html`. Nothing changes for `bridge.py` or `build.sh`: they still ship a single `index.html`.
- Until a module is extracted, its code stays where it is. The bundle output must stay byte-for-byte equivalent in behaviour, and the selftest checks that.

## Extraction order (lowest risk first, one PR each)
| Step | Module | Public API | Notes |
|---|---|---|---|
| 1 | `core/diag.js` | `diag(where, err)`, `FEAT` | Already a self-contained block in v2.5. |
| 2 | `core/state.js` | `loadState()`, `save()`, `S`, `PJ`, **`schemaVersion`**, `migrate(old)` | Adds `pk2.state.v` and a backup to `pk2.backup.<ts>` before any migration. Existing `pk2.*` keys stay readable. |
| 3 | `midi/router.js` | `noteOn/noteOff/onAt/offAt/cc/pitchBend/panic/send` | Pure logic plus a transport interface (`{ send(bytes) }`) for native, ws and stub. Tests already cover bytes and ref-counting. |
| 4 | `audio/engine.js` | `init()`, `strips`, `applyFx/applyMix`, `driveCurve`, `level()` | Exposes an `AudioEngine` interface so a native (Oboe) backend can drop in later. |
| 5 | `audio/inst.js`, `audio/drums.js`, `audio/samples.js` | `Inst`, `Slot`, `DrumKit`, `loadSet` | `loadSet` returns `{ ok, value | error }` result objects. |
| 6 | `seq/clock.js`, `seq/arp.js`, `seq/patterns.js` | one transport clock and its consumers | Timing tests: step consistency, tempo change, transport jump. |
| 7 | `ui/pages/*.js` | `{ id, render(el), dispose() }` per page | `renderSafe()` already enforces the boundary. Add `dispose()` so pages release listeners and timers. |
| 8 | `dj/deck.js` | `Deck` | It is isolated already. Add the injected-failure test for deck load. |

## Dependency rule
`ui → services (midi, audio, seq, state) → core`. Services never import UI. Pages talk to each other only through the state module and a small typed event bus (`bus.emit('transport', {...})`), never through each other's DOM.

## Fault-isolation checklist (release gate for every new module)
1. What happens if it fails at startup? (It must not stop `boot()`: wrap it in `FEAT` and keep going.)
2. What happens if it fails while in use? (It shows a local error state, and the other pages keep working.)
3. Can it corrupt `pk2.*` data? (Writes go through `state.js` only, and saves are validated before they're written.)
4. Does it hold timers, nodes or listeners? (It needs a `dispose()`, and a test that checks it's idle afterwards.)
5. Can it block the audio or UI thread? (No sync decode or I/O in handlers; heavy work in workers.)
6. Which selftest proves the failure is contained?

## Explicitly later (needs separate design and hardware)
Native Oboe/AAudio backend, an Android plugin API, PocketKeys Link (desktop), and the VST3 instrument and controller. See master spec stages 5–6. Android cannot host desktop VST3 binaries, and nothing should claim it can.
