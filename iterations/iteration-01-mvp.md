# Iteration 01 — Attention Tracker (Android MVP Specification)

**App Name:** Attention Tracker  
**Target Device:** Samsung Galaxy S26 (Android 15/16, `minSdk = 26`, `targetSdk = 35`)  
**Current APK:** `attention-tracker-v1.0.7-mvp.apk`

## Core MVP Requirements
1. **3-Level Attention Tree Taxonomy:**
   - **Level 1 — People:** Whom the attention is paid for (e.g., `Son`, `Baby`, `Self`, `Wife`, `Work Team`, `Friends`).
   - **Level 2 — Action:** What action is done during this attention (e.g., `Playing`, `Feeding`, `Sleep Soothing`, `Coding`, `Exercise`).
   - **Level 3 — Short Details:** Concise specific context (e.g., `Ball pit`, `Bottle milk`, `Cuddling to sleep`, `Attention Tracker app`), semantically deduplicated across wording and languages.
   - Strict anti-vague-label guardrail (no `"General"` / `"General Activity"` / `"Other"` prefixes).
2. **Local-First Storage (Room SQLite):**
   - Stores `activity_nodes` (3-level dynamic tree), `time_entries` (nullable `endEpochMs` for live In-Progress sessions), and `app_logs` (queryable structured traces & errors).
3. **Record (Multilingual Voice Start & End + Dual AI Engine):**
   - Separate on-the-spot Start & End recording with live ticking `HH:MM:SS` In-Progress cards and one-tap **End** button.
   - One-tap voice language selector (`Auto`, `粵語 (yue-Hant-HK)`, `中文 (zh-CN)`, `EN (en-US)`) + Android 14+ automatic multilingual language switching (`EXTRA_ENABLE_LANGUAGE_SWITCH`) so mixed Cantonese/Mandarin + English speech (e.g., `"我同Bobby去波波池玩"`) transcribes accurately.
   - User-selectable AI engine:
     - **Default:** On-Device Gemini Nano (`com.google.mlkit:genai-prompt:1.0.0-beta5` via Android AICore) — zero API key, zero cost, offline.
     - **Optional:** Cloud `gemini-3.5-flash-lite` with one-tap **Get Free API Key** setup in Settings.
4. **Observe (Metrics, Telemetry & Visuals):**
   - **Daily / Weekly / Monthly / Yearly / Custom** (with Material 3 `DatePickerDialog` From/To pickers + quick chips).
   - High-level KPI cards, animated Donut chart with accurate **Untracked** slice (`% of full window`, e.g., `24h` for Daily), 24-hour Day Timeline strip, Bar chart, and expandable 3-level **Attention Tree**.
5. **Recommend (Strictly Factual + Legitimate Research):**
   - Computes exact factual metrics from local SQLite data and pairs them with peer-reviewed research (on-device Evidence Engine + optional Gemini Research AI).
6. **Queryable Structured Logs:**
   - Captures critical traces and edge-case errors into local `app_logs` (`TRACE`/`INFO`/`WARN`/`ERROR` + JSON metadata), queryable in-app.
