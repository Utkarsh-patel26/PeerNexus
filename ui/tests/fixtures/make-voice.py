#!/usr/bin/env python3
"""Makes voice.wav: a synthetic voice (a small formant speech synthesizer, written for this project) that says nothing
in any language but has what a talking person's microphone signal has: a voiced source with a falling pitch, vowel
formants that move from syllable to syllable, consonant noise between them, and pauses between phrases. It is followed by
silence, so that looped by the browser as a fake microphone it is "someone talks for a few seconds, then stops".

It is not a recording of a person and not made with anyone's speech engine, so it carries no licence of anyone else's:
the file and this script are released under CC0 (public domain). Run: python make-voice.py
"""
import math, random, struct, wave

RATE = 16000
random.seed(7)


class Resonator:
    """A second-order digital resonator (one formant)."""

    def __init__(self, freq, bandwidth):
        self.set(freq, bandwidth)
        self.y1 = self.y2 = 0.0

    def set(self, freq, bandwidth):
        r = math.exp(-math.pi * bandwidth / RATE)
        self.c = -r * r
        self.b = 2 * r * math.cos(2 * math.pi * freq / RATE)
        self.a = 1 - self.b - self.c

    def run(self, x):
        y = self.a * x + self.b * self.y1 + self.c * self.y2
        self.y2, self.y1 = self.y1, y
        return y


# vowel formants (F1, F2, F3) in Hz: a, e, i, o, u and a schwa
VOWELS = {'a': (730, 1090, 2440), 'e': (530, 1840, 2480), 'i': (270, 2290, 3010), 'o': (570, 840, 2410), 'u': (300, 870, 2240), '@': (500, 1500, 2500)}
# a phrase: (vowel, consonant before it: 's' noise, 'p' burst, '' none, length in seconds)
PHRASE = [('@', 's', 0.16), ('e', '', 0.22), ('o', 'p', 0.20), ('@', '', 0.12), ('a', 's', 0.24), ('i', '', 0.20), ('u', 'p', 0.22), ('a', '', 0.26), ('e', 's', 0.20), ('o', '', 0.30)]


def speak(phrase, pitch0, pitch1):
    out = []
    formants = [Resonator(500, 80), Resonator(1500, 100), Resonator(2500, 150)]
    total = sum(0.06 + d for _, c, d in phrase) + 0.2
    t0 = 0.0
    phase = 0.0
    prev = VOWELS['@']
    for vowel, cons, length in phrase:
        if cons:  # the consonant: short noise (s) or a burst (p) before the vowel
            n = int(RATE * (0.07 if cons == 's' else 0.03))
            for i in range(n):
                env = math.sin(math.pi * i / n)
                out.append((random.random() * 2 - 1) * 0.25 * env * (1.0 if cons == 's' else 0.8))
        target = VOWELS[vowel]
        n = int(RATE * length)
        for i in range(n):
            frac = i / n
            f = [prev[k] + (target[k] - prev[k]) * min(1.0, frac * 3) for k in range(3)]
            for k, r in enumerate(formants):
                r.set(f[k], (80, 100, 150)[k])
            t = t0 + i / RATE
            pitch = pitch0 + (pitch1 - pitch0) * (t / total) + 6 * math.sin(2 * math.pi * 5 * t)
            phase += pitch / RATE
            phase -= int(phase)
            # a glottal pulse: a rising ramp that drops, which has the rich spectrum of a voice
            source = (1 - phase) ** 2 * 2 - 0.6
            s = sum(r.run(source) for r in formants)
            env = math.sin(math.pi * min(1.0, frac * 1.1)) ** 0.5 if frac < 0.9 else (1 - frac) * 10
            out.append(s * 0.9 * env)
        t0 += length
        prev = target
    return out


def main():
    samples = []
    for pitch0, pitch1 in ((135, 110), (150, 120)):
        samples += speak(PHRASE, pitch0, pitch1)
        samples += [0.0] * int(RATE * 0.5)  # the pause between two phrases
    peak = max(abs(s) for s in samples)
    samples = [s / peak * 0.8 for s in samples]
    samples += [0.0] * int(RATE * (9.0 - len(samples) / RATE) if len(samples) / RATE < 9.0 else 0)
    samples += [0.0] * int(RATE * 6)  # then silence: the person has stopped talking
    with wave.open('voice.wav', 'wb') as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE)
        w.writeframes(b''.join(struct.pack('<h', int(max(-1, min(1, s)) * 32767)) for s in samples))
    print(f'voice.wav: {len(samples) / RATE:.1f} s')


if __name__ == '__main__':
    main()
