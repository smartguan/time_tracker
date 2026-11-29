# Iteration 01 — Attention Tracker (Android MVP Specification)

**App Name:** Attention Tracker  
**Target Device:** Samsung Galaxy S26 (Android 15/16, `minSdk = 26`, `targetSdk = 35`)  
**Current APK:** `attention-tracker-v1.0.8-mvp.apk`

## Core MVP Requirements
1. **3-Level Attention Tree Taxonomy:**
   - **Level 1 — People:** Whom the attention is paid for (e.g., `Bobby`, `Son`, `Wife`, `Self`, `Work Team`).
   - **Level 2 — Action:** Exact core verb/action performed (e.g., `Playing`, `Buying`, `Sleeping`, `Feeding`, `Coding`) without substituting unrelated verbs.
   - **Level 3 — Short Details:** Concise specific context (e.g., `Ball pit`, `Dinner`, `Sleep`), semantically deduplicated across wording and languages.
   - Strict anti-vague-label guardrail (no `"General"` / `"General Activity"` / `"Other"` prefixes).
2. **Local-First Storage (Room SQLite):**
   - Stores `activity_nodes` (3-level dynamic tree), `time_entries` (nullable `endEpochMs` for live In-Progress sessions), and `app_logs` (queryable structured traces & errors).
3. **Record (Cantonese + English Voice Start & End + Dual AI Engine):**
   - Separate on-the-spot Start & End recording with live ticking `HH:MM:SS` In-Progress cards and one-tap **End** button.
   - Uses `yue-Hant-HK` speech recognition by default (cleanly recognizing both Cantonese and English in the same sentence, with language selector hidden for a minimal UI).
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
