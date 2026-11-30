#!/usr/bin/env python3
"""
Generates high-quality synthetic Cantonese/English/Mandarin audio clips (`evals/audio/<id>.wav`)
for every case in `evals/golden_dataset.json` using the official Gemini TTS API
(`gemini-2.5-flash-preview-tts`) with `GEMINI_API_KEY`.
"""
import base64
import json
import os
import sys
import time
import urllib.error
import urllib.request
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DATASET_PATH = ROOT / "golden_dataset.json"
AUDIO_DIR = ROOT / "audio"

SPOKEN_OVERRIDES = {
    "unseen_cantonese_arrived_legoland_asr_end": "我哋到咗Legoland啦",
}


def synthesize_gemini_tts(api_key: str, text: str, out_wav: Path):
    url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent"
    payload = {
        "contents": [
            {
                "parts": [
                    {
                        "text": f"Speak naturally as a parent logging an activity on their phone. Say ONLY the following words clearly, keeping original Cantonese/English/Mandarin pronunciation:\n{text}"
                    }
                ]
            }
        ],
        "generationConfig": {
            "responseModalities": ["AUDIO"],
            "speechConfig": {
                "voiceConfig": {
                    "prebuiltVoiceConfig": {
                        "voiceName": "Kore"
                    }
                }
            },
        },
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "x-goog-api-key": api_key,
        },
        method="POST",
    )

    last_err = None
    for attempt in range(3):
        if attempt > 0:
            time.sleep(2.5 * attempt)
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                body = json.loads(resp.read().decode("utf-8"))
            parts = body["candidates"][0]["content"]["parts"]
            inline = next(p["inlineData"] for p in parts if "inlineData" in p)
            pcm_bytes = base64.b64decode(inline["data"])
            # Gemini TTS returns 24kHz 16-bit mono signed PCM; wrap in standard WAV header
            with wave.open(str(out_wav), "wb") as wf:
                wf.setnchannels(1)
                wf.setsampwidth(2)
                wf.setframerate(24000)
                wf.writeframes(pcm_bytes)
            return
        except Exception as exc:
            last_err = exc
    raise RuntimeError(f"Gemini TTS failed after 3 attempts: {last_err}")


def main():
    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    if not api_key:
        print("[TTS] GEMINI_API_KEY not set — skipping audio synthesis.")
        return

    AUDIO_DIR.mkdir(parents=True, exist_ok=True)
    data = json.loads(DATASET_PATH.read_text(encoding="utf-8"))
    cases = data["cases"]
    generated = 0
    for idx, c in enumerate(cases):
        cid = c["id"]
        spoken = SPOKEN_OVERRIDES.get(cid, c["input"])
        out_path = AUDIO_DIR / f"{cid}.wav"
        if out_path.exists() and out_path.stat().st_size > 4000:
            print(f"[CACHE] {cid} -> {out_path.name} ({out_path.stat().st_size} bytes)")
            continue
        if generated > 0:
            time.sleep(2.0)  # polite pacing for free-tier RPM
        synthesize_gemini_tts(api_key, spoken, out_path)
        generated += 1
        print(f"[TTS] ({idx + 1}/{len(cases)}) {cid} -> {out_path.name} ({out_path.stat().st_size} bytes)")
    print(f"Done: {len(cases)} WAV clips ready in {AUDIO_DIR} ({generated} newly synthesized)")


if __name__ == "__main__":
    main()
