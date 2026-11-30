# Experiment 01: Direct Multimodal Audio-to-Gemini vs. Native ASR + Text-to-LLM

- **Date:** 2026-11-29
- **Status:** Concluded — **Reverted to Native ASR → LLM**
- **Commit (experiment):** `8a124cc` (`v1.0.24-mvp`)
- **Commit (eval run):** `5ce1f4e` (GitHub Actions run `46329656205`)

## 1. Hypothesis
Sending a recorded AAC/WAV voice clip directly to **Gemini 3.5 Flash-Lite** (`inlineData: audio/mp4`) alongside `KNOWN PERSONS` (`Bobby`, `Seth`, `Chloe`) and `ACTIVE ACTIVITIES` (`Driving → Legoland`) could outperform Android's context-free OS speech-to-text (`SpeechRecognizer` with `yue-Hant-HK`) by reducing proper-noun phonetic mishearings (e.g., `"Barbie"` for `"Bobby"`, `"呢個靚"` for `"Legoland"`).

## 2. Benchmark Results (Same 33 Golden Cases, Live Gemini 3.5 Flash-Lite)

| Pipeline | Live Score | Excluding 503/429 | UX & Latency |
| :--- | :---: | :---: | :--- |
| **Native ASR (`yue-Hant-HK`) → Text-to-LLM** | **32 / 33 (97.0%)** | **97.0%** | 1-tap auto-stop, live streaming transcript, works with On-Device Nano & Cloud Flash-Lite |
| **Direct Audio → Multimodal LLM** | **27 / 33 (81.8%)** | **27 / 32 (84.4%)** | Requires 2nd tap to stop recording, no live transcript, Cloud-only (Nano Prompt API has no audio-in) |

### Observed Direct-Audio Failure Modes
1. **Short Cantonese audio hallucinations:**
   - `"買完晚餐啦"` was misheard as **`"馬雲晚餐啦"`** (*Jack Ma dinner*), causing `END` matching to fail (`matchedActiveActivityId = null`).
   - `"沖涼"` (2 syllables) was misheard as **`"異殼"`** and classified as `Self → Chilling`.
2. **Cognitive load / multitasking degradation on Lite model:**
   - Asking Flash-Lite to simultaneously transcribe raw audio AND apply strict classification rules caused regressions even when the words were heard accurately:
     - `"整緊早餐畀我同埋Bobby"` → dropped `Self` (`Bobby` instead of `Bobby & Self`).
     - `"頭先同老婆食左四十五分鐘lunch"` → missed `COMPLETE_RANGE` and `Wife` (`START | Self → Eating → Lunch`).
3. **Where Direct Audio succeeded:**
   - Proper nouns with active context (`"我哋到咗Legoland啦"`, `"去 Costco 買嘢"`, `"Reading bedtime story to Barbie"`).

## 3. Decision
**Stay completely on Native Speech-to-Text (`VoiceCaptureManager`) → LLM** for both On-Device Gemini Nano and Cloud Gemini 3.5 Flash-Lite:
- **+12.6% higher semantic accuracy (97.0% vs. 84.4%)** on Cantonese/English/Mandarin mixed inputs.
- **Better mobile UX:** 1-tap voice capture with auto-stop + live streaming transcript.
- **Proper-noun drift is already mitigated** with zero audio overhead via:
  1. Learned per-person phonetic `aliases` (`"barbie"` → `Bobby`) in `persons.json`.
  2. Context-aware ASR-drift matching in the classification prompt (`"我哋到咗呢個靚啦"` → `END` active `Driving → Legoland`).
- **Faster CI:** Removing TTS synthesis + 33 audio API calls cuts eval runtime significantly and avoids Gemini free-tier rate limits.

## 4. Revisit Criteria
Re-evaluate direct multimodal audio only when:
- Next-gen Gemini Lite / on-device Gemini Nano models support native streaming audio-in with Cantonese WER equal to or better than dedicated OS ASR without degrading JSON classification accuracy, **or**
- We add an iOS client where Safari/Web speech-to-text is unavailable (though native SwiftUI `SFSpeechRecognizer` with `yue-HK` should still be evaluated first).
