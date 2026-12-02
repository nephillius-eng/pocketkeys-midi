# First-launch guided tour: design draft (Stage 4, not built yet)

## Behaviour
- Shows once after the boot tap. It stores **only** `pk2.tour = { v:1, done:true|false, step:n }` and never touches `pk2.state`.
- Controls: Next, Back and Skip are always visible, with "Step 3 of 12" progress. Skipping counts as done. It can be replayed from ☰ quick menu → "guided tour" and from SETUP → Help.
- Two lengths: **Quick** (5 steps: deck, PLAY, PADS, mode pill, quick menu) and **Full** (12 steps, below).
- The overlay is a dimmed layer with a cut-out around the real element (measured with `getBoundingClientRect`) and a callout placed on whichever side has room in the 891×411 landscape view.
- While the tour runs, it swallows pointer events outside the callout, so no notes, MIDI or audio fire by accident.
- Versioned: a v2 tour can add "what's new" steps, which are shown only to users with `pk2.tour.v < 2`.
- Fault boundary: if an anchor is missing or the tour throws, it closes itself and logs to `diag('tour', e)`. It never blocks the app.
- If a step's anchor only exists in the other mode (for example the MIX CC surface in MIDI mode), the callout explains how to switch modes instead of pointing at nothing.

## Steps and real UI anchors (ids and classes that exist in v2.5)
| # | Step | Anchor | Page switched to |
|---|---|---|---|
| 1 | Welcome: standalone instrument + MIDI controller | `#screen` (LCD) | — |
| 2 | Workspaces bar | `#bar` | — |
| 3 | Mode pill: auto / MIDI / instrument | `#modePill` | — |
| 4 | PLAY: keys, velocity by height, octave | `#kb0`, `#pbWheel`, `#modWheel` | play |
| 5 | Encoders change meaning per page; SHIFT layer | `#encs`, `#shiftBtn` | play |
| 6 | PADS: banks, repeat, chop | `#padGrid`, `#padSide` | pads |
| 7 | SOUND: library, slots A/B, your samples | `#cats`, `#sgrid`, `#sndParams` | sound |
| 8 | PATTERN: steps / roll / velocity, undo | `#patCv`, `#patTools`, `#plist` | pattern |
| 9 | SONG: clips, loop region | `#songCv`, `#songTools` | song |
| 10 | DJ: load, cue, loops, crossfader | `#pg-dj .djscreen`, `#pg-dj .djctl` | dj |
| 11 | MIX / DELIVER: strips, master, record WAV, export .mid | `#pg-mix`, `#pg-deliver .bigrec` | mix → deliver |
| 12 | Connect + setup: USB MIDI, FL, ☰ menu, Diagnostics | `.qbtn`, `#setup` | — |

Transport (`#bPlay`, `#bStop`, `#bRec`) and sustain (`#susBtn`) are pointed out on step 4.

## Tests to add with it
- First launch shows the tour, and Skip followed by a reload stays skipped.
- Replay from the quick menu starts at step 1.
- Back and Next go through every step, and each anchor resolves and sits inside the viewport.
- An injected failure on a missing anchor makes the tour close itself and leaves the app usable.
- No MIDI bytes and no audio voices are produced while the tour is open.
