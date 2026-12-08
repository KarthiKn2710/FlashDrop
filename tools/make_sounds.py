"""Synthesises FlashDrop's sound effects from scratch, so they carry no third-party copyright.

    python tools/make_sounds.py

Writes 16-bit mono WAV files to core/designsystem/src/main/res/raw/. Pure standard library.
"""
import math
import os
import random
import struct
import wave

RATE = 44100
OUT = os.path.join(os.path.dirname(__file__), "..", "core", "designsystem", "src", "main", "res", "raw")


def envelope(t, attack, decay):
    """Fast linear attack, exponential decay: a soft struck sound."""
    if t < attack:
        return t / attack
    return math.exp(-(t - attack) / decay)


def render(duration, voices):
    """voices: list of (start_s, freq, gain, decay, attack, bend) where bend is Hz/s of pitch drift."""
    n = int(duration * RATE)
    data = [0.0] * n
    for start, freq, gain, decay, attack, bend in voices:
        first = int(start * RATE)
        phase = 0.0
        for i in range(first, n):
            t = (i - first) / RATE
            f = freq + bend * t
            phase += 2 * math.pi * f / RATE
            env = envelope(t, attack, decay)
            if env < 1e-4 and t > attack:
                break
            # running phase keeps a pitch bend smooth; the octave fades faster: a soft bell
            sample = math.sin(phase) + 0.15 * math.sin(2 * phase) * math.exp(-t / (decay * 0.5))
            data[i] += gain * env * sample
    return data


def finish(data, peak=0.5, fade_ms=8):
    top = max(abs(x) for x in data) or 1.0
    data = [x / top * peak for x in data]
    fade = int(RATE * fade_ms / 1000)
    for i in range(fade):
        data[-1 - i] *= i / fade
    return data


def write(name, data):
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, name + ".wav")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(b"".join(struct.pack("<h", int(max(-1, min(1, x)) * 32767)) for x in data))
    print(path, round(len(data) / RATE, 2), "s")


def radar():
    """A soft sonar ping with two faint, lower echoes, like a sweep returning."""
    voices = [
        (0.00, 1180, 1.00, 0.22, 0.004, -60),
        (0.16, 1180, 0.22, 0.20, 0.010, -60),
        (0.32, 1180, 0.08, 0.18, 0.015, -60),
    ]
    data = render(0.95, voices)
    # a whisper of air under the ping
    random.seed(7)
    for i in range(int(0.05 * RATE)):
        data[i] += 0.02 * random.uniform(-1, 1) * (1 - i / (0.05 * RATE))
    return finish(data, peak=0.32)


def success():
    """Three rising bell notes (E5, G#5, B5) ending on a held E6 shimmer: a bright 'done'."""
    notes = [(0.00, 659.25), (0.09, 830.61), (0.18, 987.77)]
    voices = [(s, f, 0.8, 0.35, 0.004, 0) for s, f in notes]
    voices.append((0.27, 1318.5, 1.0, 0.55, 0.006, 0))
    voices.append((0.27, 1975.5, 0.12, 0.30, 0.010, 0))
    return finish(render(1.2, voices), peak=0.45)


def failure():
    """Two soft descending notes (A4 to E4), rounder and lower than success: gentle, not alarming."""
    voices = [
        (0.00, 440.0, 0.9, 0.22, 0.008, -15),
        (0.16, 329.6, 1.0, 0.38, 0.010, -20),
    ]
    return finish(render(0.85, voices), peak=0.42)


if __name__ == "__main__":
    write("fd_radar", radar())
    write("fd_success", success())
    write("fd_failure", failure())
