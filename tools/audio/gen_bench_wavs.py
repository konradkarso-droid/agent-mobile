#!/usr/bin/env python3
"""Генерирует три WAV для прогона стенда AudioBench: слогоподобное «голосовое»,
«трек» и тишина. Только stdlib: math, random, struct, wave.

ЗАЧЕМ. Стенду (desktop/com/uroboros/audio/jvm/AudioBench.kt) нужен WAV моно
PCM16; пока живых файлов под рукой нет, синтетика даёт быструю проверку, что
настольный слой собран и строки приборов печатаются.

ЧЕГО НЕ УМЕЕТ: это не тест и не живая разметка. Пороги приборов проверяются
юнит-тестами (app/src/test/java/com/uroboros/audio) и живыми замерами
(docs/audio.md, «Где сверено»); синтетика не заменяет ни то, ни другое.

Запуск: python3 tools/audio/gen_bench_wavs.py [каталог]   (по умолчанию /tmp)
Имена фиксированы: bench_voice.wav, bench_track.wav, bench_silence.wav.
"""
import math
import random
import struct
import sys
import wave

SR = 16000


def write_wav(path, pcm):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        frames = bytearray()
        for x in pcm:
            v = max(-32768, min(32767, int(round(x * 32767))))
            frames += struct.pack("<h", v)
        w.writeframes(bytes(frames))


def voice_like(sec=6.0):
    """Шумовые всплески с тихими промежутками — слогоподобная речь."""
    rnd = random.Random(7)
    out = []
    n = int(sec * SR)
    for i in range(n):
        amp = 0.5 if (i // SR) % 2 == 0 else 0.05
        out.append((rnd.random() * 2 - 1) * amp)
    return out


def track_like(sec=6.0):
    """Устойчивые интервалы со сменой аккорда каждые полсекунды."""
    out = []
    chords = [(261.63, 329.63), (392.0, 493.88), (349.23, 440.0), (293.66, 349.23)]
    n = int(sec * SR)
    for i in range(n):
        a, b = chords[(i // (SR // 2)) % len(chords)]
        out.append(0.4 * (math.sin(2 * math.pi * a * i / SR) + math.sin(2 * math.pi * b * i / SR)))
    return out


if __name__ == "__main__":
    out_dir = sys.argv[1] if len(sys.argv) > 1 else "/tmp"
    paths = []
    for name, pcm in (
        ("bench_voice.wav", voice_like()),
        ("bench_track.wav", track_like()),
        ("bench_silence.wav", [0.001] * SR * 5),
    ):
        path = out_dir.rstrip("/") + "/" + name
        write_wav(path, pcm)
        paths.append(path)
    print("готово: " + " ".join(paths))
