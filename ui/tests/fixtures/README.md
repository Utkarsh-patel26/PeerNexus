# Test fixtures

## voice.wav

A synthetic voice, 16 kHz mono 16-bit, 15 seconds: about six seconds of "someone talking" (a voiced source with a falling
pitch, vowel formants that move from syllable to syllable, consonant noise, a pause between two phrases), then silence.
It is the fake microphone of `ui/scripts/e2e-duck.mjs` (`--use-file-for-fake-audio-capture`), which plays it in a loop, so
a person talks for a few seconds and stops, over and over.

It is made by `make-voice.py` (a small formant speech synthesizer written for this project, no speech engine and no
recording of a person is involved), so it carries nobody else's licence: the file and the script are released under
**CC0 1.0** (public domain). Regenerate it with `python make-voice.py`.
