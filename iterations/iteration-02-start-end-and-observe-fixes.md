# Iteration 02 — On-the-Spot Start/End Consolidation & Observe Accuracy Fixes

**Date:** 2026-11-28  
**APK:** `time-tracker-v1.0.2-mvp.apk`

## User Feedback Addressed
1. **Separate On-the-Spot Start & End Recording (`Record`):**
   - Users record when an activity starts (without knowing when it will end) and record when it ends later.
   - `TimeEntryEntity.endEpochMs` is nullable (`null` = active In-Progress session persisted locally in Room).
   - Live ticking `HH:MM:SS` **In Progress** card with one-tap **End** button.
   - Voice End commands (`"Done"`, `"Stop"`, `"Finished baby eating"`) use semantic similarity (`ActivityTreeCategorizer.semanticPhraseSimilarity`) to match and consolidate with the corresponding active session even when worded differently.
2. **Custom Time Window Picker (`Observe` → `Custom`):**
   - Added interactive Material 3 `DatePickerDialog` buttons (**From** / **To**) plus quick range chips (`Last 3d`, `Last 7d`, `Last 30d`).
3. **Accurate Category Distribution with `Untracked` Time (`Observe`):**
   - Fixed misleading 100% chart bug: percentages are now calculated against the **full time window** (e.g., `24h = 1,440m` for Daily).
   - Added an explicit muted **Untracked** slice (e.g., 1h of Baby Feeding in a 24h day now displays **`1h (4.2%)`** and **`Untracked: 23h (95.8%)`**).
   - Center of Donut displays `Tracked / Window Total` (e.g., `1h of 24h`).
4. **Iteration Specs & Dev Principles:**
   - Added `iterations/` directory to document each iteration's spec and updated `AGENTS.md`.
