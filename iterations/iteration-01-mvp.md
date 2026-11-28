# Iteration 01 — Android MVP Specification

**Target Device:** Samsung Galaxy S26 (Android 15/16, `minSdk = 26`, `targetSdk = 35`)  
**Current APK:** `time-tracker-v1.0.3-mvp.apk`

## Core MVP Requirements
1. **Local-First Storage (Room SQLite):**
   - Stores `activity_nodes` (dynamic hierarchical tree), `time_entries` (nullable `endEpochMs` for active sessions), and `app_logs` (queryable structured traces & errors).
2. **Record (On-the-Spot Voice Start & End + LLM Semantic Engine):**
   - Users record **start** and **end** times separately on the spot (when each event occurs), plus optional retrospective ranges.
   - Live ticking **In Progress** session cards with one-tap **End** button.
   - **LLM Semantic Understanding (`LlmSemanticEngine` via `gemini-2.5-flash-lite` — \$0.10/1M input, \$0.40/1M output):** Replaces brittle local regex/synonym logic so any language or mixed-language input (e.g., `"play in 波波池 with my son"` ↔ `"ball pit with my boy"` ↔ `"玩完波波池了"`) is accurately understood, matched to active sessions on END, deduplicated onto existing tree nodes, or dynamically grown into new tree branches.
3. **Observe (Metrics, Telemetry & Visuals):**
   - **Daily / Weekly / Monthly / Yearly / Custom** time-window queries (Custom includes Material 3 `DatePickerDialog` From/To pickers + quick range chips).
   - High-level KPI cards, animated Donut chart, 24-hour Day Timeline strip, Bar chart, and expandable Activity Tree.
   - **Full-Window Accuracy:** Category distribution percentages are calculated against the full selected window (e.g., `24h` for Daily) with an explicit **Untracked** slice so 1 hour of activity displays `4.2%` (with `95.8%` Untracked), never a misleading `100%`.
4. **Recommend (Strictly Factual + Legitimate Research):**
   - Computes exact factual metrics from local SQLite data and pairs them with peer-reviewed research (on-device Evidence Engine + optional Gemini Research AI).
5. **Queryable Structured Logs:**
   - Captures critical traces and edge-case errors into local `app_logs` (`TRACE`/`INFO`/`WARN`/`ERROR` + JSON metadata), queryable via the in-app Logs & Settings dialog.
