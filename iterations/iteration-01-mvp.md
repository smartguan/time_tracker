# Iteration 01 — Initial Android MVP

**Date:** 2026-11-28  
**APK:** `time-tracker-v1.0.0-mvp.apk`

## Scope & Requirements
1. Lightweight native Android app (Kotlin + Jetpack Compose + Material 3) targeting Samsung S26 (`minSdk = 26`, `targetSdk = 35`).
2. Local on-device storage using Room SQLite (`activity_nodes`, `time_entries`, `app_logs`).
3. Three primary tabs:
   - **Record:** Voice input via `SpeechRecognizer` using user's `Locale` and `ZoneId` + manual text fallback.
   - **Observe:** Daily / Weekly / Monthly / Yearly / Custom time-window queries with KPI cards, Donut chart, 24h timeline strip, Bar chart, and expandable Activity Tree.
   - **Recommend:** Strictly factual metrics paired with peer-reviewed research findings (on-device engine + optional Gemini Research AI).
4. Dynamic hierarchical activity tree:
   - Groups related activities under parent nodes (e.g., `Feeding Baby` & `Cuddling Baby to Sleep` → `Baby Sitting`).
   - Merges semantically equivalent phrases onto the same node (e.g., `"feeding baby"` & `"baby eating"`).
   - Dynamically grows new branches and leaf nodes as new activities are logged.
5. Structured queryable logs (`app_logs`) capturing critical traces and edge-case errors.
