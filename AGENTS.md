# Global App Development Principles (`time_tracker`)

These principles apply to **all development iterations** of the `time_tracker` Android app:

1. **MVP End-to-End First — No Overengineering:**
   - Focus on getting the MVP working end-to-end cleanly.
   - At most **1 review iteration** per change; avoid premature abstractions, unnecessary DI frameworks, or bloated third-party libraries.
2. **Log Edge Cases Instead of Over-Handling Up Front:**
   - For edge cases and corner cases, capture structured error/warn logs into the local queryable `app_logs` database table (`AppLogger`) so they can be queried and addressed based on real production traces — do not over-engineer speculative edge-case handlers before they occur in production.
3. **Factual Grounding for Recommendations:**
   - All recommendations must be strictly grounded in the user's actual locally logged data combined with legitimate, verifiable research findings. Never fabricate metrics or assumptions.
4. **Local-First & Lightweight (Samsung S26 Target):**
   - Store all user time entries, dynamic activity tree nodes, and structured logs locally in SQLite (Room).
   - Keep binary size, memory footprint, and startup time minimal.
5. **Document Every Iteration Spec:**
   - Record the spec and changes for each development iteration as a Markdown file inside `iterations/` (e.g., `iterations/iteration-01-mvp.md`, `iterations/iteration-02-...md`).
6. **Run Offline Evals After Every Prompt Change:**
   - Whenever the parsing or classification prompt in `LlmSemanticEngine.kt` is modified, update `evals/golden_dataset.json` (classification) and `evals/start_end_consolidation_dataset.json` (multi-turn start/end consolidation) with any newly discovered failure cases and run `./gradlew testDebugUnitTest` (with `GEMINI_API_KEY` set for live golden scoring) to verify pass rate `>= 90%`.
