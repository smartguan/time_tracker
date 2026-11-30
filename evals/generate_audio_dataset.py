#!/usr/bin/env python3
"""
Generates deterministic synthetic Cantonese/English/Mandarin audio clips (`evals/audio/<id>.wav`
or `.mp3`) for every case in `evals/golden_dataset.json`:
  1. Primary: Microsoft neural `edge-tts` (`zh-HK-WanLungNeural` for Cantonese/mixed,
     `zh-CN-YunxiNeural` for Mandarin, `en-US-GuyNeural` for English).
  2. Fallback: Official Gemini TTS (`gemini-2.5-flash-preview-tts`, pure text).
  3. Last-resort fallback: `gTTS`.
"""
import asyncio
import base64
import json
import os
import re
import time
import urllib.request
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DATASET_PATH = ROOT / "golden_dataset.json"
AUDIO_DIR = ROOT / "audio"

SPOKEN_OVERRIDES = {
    "unseen_cantonese_arrived_legoland_asr_end": "我哋到咗Legoland啦",
}


def pick_edge_voice(case_id: str, text: str) -> str:
    if "mandarin" in case_id:
        return "zh-CN-YunxiNeural"
    if re.search(r"[\u4e00-\u9fff]", text):
        return "zh-HK-WanLungNeural"
    return "en-US-GuyNeural"


async def try_edge_tts(case_id: str, text: str, out_mp3: Path) -> bool:
    try:
        import edge_tts
        voice = pick_edge_voice(case_id, text)
        communicate = edge_tts.Communicate(text=text, voice=voice)
        await communicate.save(str(out_mp3))
        return out_mp3.exists() and out_mp3.stat().st_size > 1000
    except Exception as exc:
        print(f"[WARN] edge-tts failed for {case_id}: {exc}")
        if out_mp3.exists():
            out_mp3.unlink()
        return False


def try_gemini_tts(api_key: str, case_id: str, text: str, out_wav: Path) -> bool:
    if not api_key:
        return False
    try:
        url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent"
        payload = {
            "contents": [{"parts": [{"text": text}]}],
            "generationConfig": {
                "responseModalities": ["AUDIO"],
                "speechConfig": {
                    "voiceConfig": {"prebuiltVoiceConfig": {"voiceName": "Kore"}}
                },
            },
        }
        req = urllib.request.Request(
            url,
            data=json.dumps(payload).encode("utf-8"),
            headers={"Content-Type": "application/json", "x-goog-api-key": api_key},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=25) as resp:
            body = json.loads(resp.read().decode("utf-8"))
        parts = body["candidates"][0]["content"]["parts"]
        inline = next(p["inlineData"] for p in parts if "inlineData" in p)
        pcm_bytes = base64.b64decode(inline["data"])
        with wave.open(str(out_wav), "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(24000)
            wf.writeframes(pcm_bytes)
        return out_wav.exists() and out_wav.stat().st_size > 4000
    except Exception as exc:
        print(f"[WARN] Gemini TTS failed for {case_id}: {exc}")
        if out_wav.exists():
            out_wav.unlink()
        return False


def try_gtts(case_id: str, text: str, out_mp3: Path) -> bool:
    try:
        from gtts import gTTS
        lang = "zh-TW" if re.search(r"[\u4e00-\u9fff]", text) else "en"
        gTTS(text=text, lang=lang).save(str(out_mp3))
        return out_mp3.exists() and out_mp3.stat().st_size > 1000
    except Exception as exc:
        print(f"[WARN] gTTS failed for {case_id}: {exc}")
        return False


async def main():
    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    AUDIO_DIR.mkdir(parents=True, exist_ok=True)
    data = json.loads(DATASET_PATH.read_text(encoding="utf-8"))
    cases = data["cases"]

    for idx, c in enumerate(cases):
        cid = c["id"]
        spoken = SPOKEN_OVERRIDES.get(cid, c["input"])
        mp3_path = AUDIO_DIR / f"{cid}.mp3"
        wav_path = AUDIO_DIR / f"{cid}.wav"
        if (mp3_path.exists() and mp3_path.stat().st_size > 1000) or (wav_path.exists() and wav_path.stat().st_size > 4000):
            print(f"[CACHE] ({idx + 1}/{len(cases)}) {cid}")
            continue

        if await try_edge_tts(cid, spoken, mp3_path):
            print(f"[TTS:edge] ({idx + 1}/{len(cases)}) {cid} -> {mp3_path.name} ({mp3_path.stat().st_size} bytes)")
        elif try_gemini_tts(api_key, cid, spoken, wav_path):
            print(f"[TTS:gemini] ({idx + 1}/{len(cases)}) {cid} -> {wav_path.name} ({wav_path.stat().st_size} bytes)")
            time.sleep(1.5)
        elif try_gtts(cid, spoken, mp3_path):
            print(f"[TTS:gtts] ({idx + 1}/{len(cases)}) {cid} -> {mp3_path.name} ({mp3_path.stat().st_size} bytes)")
        else:
            raise RuntimeError(f"All TTS engines failed for case {cid}")

    print(f"Done: {len(cases)} audio clips ready in {AUDIO_DIR}")


if __name__ == "__main__":
    asyncio.run(main())
