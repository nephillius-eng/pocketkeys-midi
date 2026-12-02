# name=PocketKeys
"""
FL Studio MIDI script for the PocketKeys phone controller.

Install: copy this whole "PocketKeys" folder to
  Documents\\Image-Line\\FL Studio\\Settings\\Hardware\\PocketKeys\\device_PocketKeys.py
then in FL: Options > MIDI Settings > Input > select your loopMIDI port > Controller type: "PocketKeys".

Notes, pitch bend, mod wheel, sustain, XY pad and faders pass straight through to FL
(so "Link to controller" still works for every knob). This script only adds the
MIX-tab transport buttons.
"""
import channels
import general
import midi
import patterns
import transport

CC_REW, CC_PLAY, CC_STOP, CC_REC, CC_LOOP, CC_FF = 102, 103, 104, 105, 106, 107
CC_METRO, CC_UNDO, CC_CH_PREV, CC_CH_NEXT, CC_PAT_PREV, CC_PAT_NEXT = 108, 109, 110, 111, 112, 113
HANDLED = set(range(102, 114))


def OnInit():
    print("PocketKeys script ready")


def _select_channel(step):
    count = channels.channelCount()
    if count:
        channels.selectOneChannel((channels.selectedChannel() + step) % count)


def _jump_pattern(step):
    n = patterns.patternNumber() + step
    if 1 <= n <= patterns.patternCount() + 1:
        patterns.jumpToPattern(n)


def OnControlChange(event):
    num, val = event.data1, event.data2
    if num not in HANDLED:
        return                      # let FL handle it normally (Link to controller etc.)
    event.handled = True
    try:
        if num == CC_REW:
            transport.rewind(midi.SS_Start if val else midi.SS_Stop)
        elif num == CC_FF:
            transport.fastForward(midi.SS_Start if val else midi.SS_Stop)
        elif not val:
            return                  # all other buttons fire on press only
        elif num == CC_PLAY:
            transport.start()
        elif num == CC_STOP:
            transport.stop()
        elif num == CC_REC:
            transport.record()
        elif num == CC_LOOP:
            transport.setLoopMode()
        elif num == CC_METRO:
            transport.globalTransport(midi.FPT_Metronome, 1)
        elif num == CC_UNDO:
            general.undoUp()
        elif num == CC_CH_PREV:
            _select_channel(-1)
        elif num == CC_CH_NEXT:
            _select_channel(1)
        elif num == CC_PAT_PREV:
            _jump_pattern(-1)
        elif num == CC_PAT_NEXT:
            _jump_pattern(1)
    except Exception as exc:        # never let a script error kill the controller
        print("PocketKeys:", exc)
