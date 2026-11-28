# Time Tracker (Android MVP)

Lightweight, local-first Android mobile app targeting modern Samsung Galaxy devices (including **Samsung S26** / Android 15–16).

## Core MVP Features

1. **Record (Voice-First & Timezone/Locale Aware)**
   - Uses Android's `SpeechRecognizer` in the user's device `Locale` and `ZoneId`.
   - Parses natural utterances with start & end times (e.g., *"Feeding baby from 9:00 AM to 9:30 AM"*, *"Baby eating 2pm to 2:45pm"*, *"Cuddling baby to sleep 14:00 to 14:35"*) or durations (*"Morning walk for 35 minutes"*).
2. **Dynamic Hierarchical Activity Tree**
   - Automatically groups related activities under parent branches (e.g., **Feeding Baby** & **Cuddling Baby to Sleep** → **Baby Sitting**).
   - Semantically merges differently worded activities onto the same node (e.g., *"feeding baby"* and *"baby eating"* → **Feeding Baby**).
   - Dynamically grows new branches and nodes as new activities are logged.
3. **Observe (Metrics, Telemetry & Visuals)**
   - Query by **Daily**, **Weekly**, **Monthly**, **Yearly**, or **Custom** time windows.
   - High-level KPI cards, animated Donut chart, 24-hour Day Timeline strip, Bar chart, and expandable Activity Tree.
4. **Recommend (Strictly Factual + Research-Backed)**
   - Computes exact factual metrics from local Room SQLite data and pairs them with peer-reviewed research (UCI context-switching, 90-minute ultradian cycles, AASM circadian rhythm, WHO activity guidelines).
   - Optional **Gemini Research AI** synthesis when you provide a Gemini API key in Settings.
5. **Local Storage & Queryable Structured Logs**
   - All time entries, tree nodes, and structured `app_logs` (`TRACE`, `INFO`, `WARN`, `ERROR` + JSON metadata) are stored locally in Room SQLite and queryable via the in-app Logs & Settings dialog.

## Development Principles

See [`AGENTS.md`](AGENTS.md) for the global development principles governing all iterations of this project.

## Build & Install on Samsung S26

```bash
# Run JVM unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Install via ADB on connected Samsung S26
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
