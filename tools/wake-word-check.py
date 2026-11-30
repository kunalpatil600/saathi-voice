#!/usr/bin/env python3
"""
Offline check of the "Hey Maya" wake word: how often it wakes on the phrase, and on other phrases.

Speaks test phrases with a small TTS voice at three speeds and three volumes (close, normal, far from the
phone), feeds them in 100 ms chunks through the same model, keywords and automatic gain as the app
(SherpaWakeWordDetector + WakeGain), and counts detections for a few threshold/boost pairs.
A synthetic voice is not a real user: confirm on a phone with real speakers afterwards.

Setup (once):
  python3 -m venv /tmp/kws && /tmp/kws/bin/pip install "sherpa-onnx==1.12.40" numpy   # 2.x has no built-in TTS frontend
  curl -fsSL https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-amy-low.tar.bz2 | tar xj -C /tmp
Run:
  /tmp/kws/bin/python tools/wake-word-check.py /tmp/vits-piper-en_US-amy-low [keywords.txt] [--no-gain]
"""
import os
import sys

import numpy as np
import sherpa_onnx

KWS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "android", "src", "main", "assets", "kws")
WAKE = ["Hey Maya", "Hey Maya!", "Hey, Maya.", "hey maaya", "Hai Maya", "Hey Maya, open YouTube"]
OTHER = ["Hey, my phone is here", "Hi, my name is Ramesh", "Hey, I am here", "My dear", "Hello", "My name is Maya",
         "Hey man", "Hey, may I come in", "Okay Google", "Hey Mia", "play a comedy video"]
SETTINGS = [(0.25, 1.5), (0.20, 2.0), (0.15, 2.0)]  # (threshold, boost); the app uses 0.15 / 2.0


class WakeGain:
    """Same as android/.../voice/WakeGain.kt."""

    def __init__(self, target=0.5, max_gain=8.0, floor=0.01, decay=0.93):
        self.target, self.max_gain, self.floor, self.decay, self.env = target, max_gain, floor, decay, 0.0

    def apply(self, chunk):
        peak = float(np.max(np.abs(chunk))) if len(chunk) else 0.0
        self.env = max(self.env * self.decay, peak, self.floor)
        return np.clip(chunk * min(self.max_gain, max(1.0, self.target / self.env)), -1, 1).astype(np.float32)


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    use_gain = "--no-gain" not in sys.argv
    voice = args[0]
    keywords = args[1] if len(args) > 1 else os.path.join(KWS, "keywords.txt")
    onnx = next(f for f in os.listdir(voice) if f.endswith(".onnx"))
    tts = sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
        vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=os.path.join(voice, onnx), tokens=os.path.join(voice, "tokens.txt"),
                                                   data_dir=os.path.join(voice, "espeak-ng-data")), num_threads=2)))

    def speak(text, speed):
        audio = tts.generate(text, sid=0, speed=speed)
        x = np.array(audio.samples, dtype=np.float32)
        n = int(len(x) * 16000 / audio.sample_rate)
        return np.interp(np.linspace(0, len(x) - 1, n), np.arange(len(x)), x).astype(np.float32)

    clips = [(text in WAKE, text, speed, volume, speak(text, speed) * volume)
             for text in WAKE + OTHER for speed in (0.8, 1.0, 1.2) for volume in (1.0, 0.2, 0.05)]

    for threshold, boost in SETTINGS:
        spotter = sherpa_onnx.KeywordSpotter(
            tokens=os.path.join(KWS, "tokens.txt"), encoder=os.path.join(KWS, "encoder.int8.onnx"),
            decoder=os.path.join(KWS, "decoder.onnx"), joiner=os.path.join(KWS, "joiner.int8.onnx"), num_threads=1,
            max_active_paths=4, keywords_file=keywords, keywords_score=boost, keywords_threshold=threshold,
            num_trailing_blanks=1, provider="cpu")
        woke = {True: 0, False: 0}
        missed, false_wakes = [], []
        for is_wake, text, speed, volume, audio in clips:
            stream, gain = spotter.create_stream(), WakeGain()
            padded = np.concatenate([np.zeros(8000, np.float32), audio, np.zeros(16000, np.float32)])
            heard = False
            for i in range(0, len(padded), 1600):
                chunk = padded[i:i + 1600]
                stream.accept_waveform(16000, gain.apply(chunk) if use_gain else chunk)
                while spotter.is_ready(stream):
                    spotter.decode_stream(stream)
                    if spotter.get_result(stream):
                        heard = True
                        spotter.reset_stream(stream)
            woke[is_wake] += heard
            if is_wake and not heard:
                missed.append((text, speed, volume))
            if heard and not is_wake:
                false_wakes.append((text, speed, volume))
        n_wake = sum(1 for c in clips if c[0])
        print(f"threshold={threshold} boost={boost}: woke on {woke[True]}/{n_wake} wake phrases, "
              f"{woke[False]}/{len(clips) - n_wake} other phrases")
        for volume in (1.0, 0.2, 0.05):
            print(f"  volume {volume}: missed {sum(1 for m in missed if m[2] == volume)}/{n_wake // 3}")
        for f in false_wakes:
            print("  false wake:", f)


if __name__ == "__main__":
    main()
