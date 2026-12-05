# Requirements & Architecture Specification

## 1. Overview

**Learning Path Planner** is a Kotlin + Ktor REST service with an embedded Web UI and DeepSeek integration. It strictly separates **deterministic graph & state logic** from **dynamic LLM personalization** (with deterministic fallbacks).

---

## 2. Static (Deterministic) vs. Dynamic (DeepSeek) Boundary

| Capability | Static / Deterministic Core | Dynamic / DeepSeek Layer (with Fallback) |
|---|---|---|
| **1. Skill Profile** | Profile CRUD, `skills.json` ID/name normalization, manual skill/level/years editing | **CV / Website URL Skill Extractor:** Parses pasted CV text or fetched webpage text into candidate skills, levels, and experience summary |
| **2. Gap Analysis** | `skills.json` `parent_id` prerequisite traversal, **0.0–1.0 similarity/readiness score**, manual add/remove/restore | Optional complementary skill hints |
| **3. Learning Path** | Rule-based topological roadmap (minimal skeleton: ordered skills, prerequisites, base hours) | **Topic Breakdown & Tutor Mode:** Splits each skill into sub-topics (e.g., *Polymorphism, Parallel Processing, Memory Management*) with explanations & mini-exercises |
| **4. Progress & Replan** | Step & sub-topic completion (`DONE`/`IN_PROGRESS`/`SKIPPED`/`PENDING`), `%` progress, next step, replan impact log | Updated progress state feeds into subsequent tutoring & coaching calls |
| **5. Context-Aware Coach** | Deterministic next-step coaching when offline or on LLM failure | Pre-seeded with profile, 0–1 gap scores, active path, and completed steps for targeted Q&A |

---

## 3. Functional Requirements & Acceptance Criteria

### FR-1: Skill Profile & CV/URL Extraction
- **FR-1.1:** Users can create, read, update, list, and delete profiles (`name`, `experienceSummary`, `currentSkills[]`, `goal`).
- **FR-1.2:** Goals support `ROLE`, `PROJECT`, and `STACK` with `targetSkillIds` and optional `customSkills`.
- **FR-1.3:** `POST /api/agent/extract-skills` accepts `cvText` and/or `websiteUrl`, uses DeepSeek to extract `skills[]` (mapped to `skills.json` when possible), estimated levels, and `experienceSummary`.
- **FR-1.4 (Fallback):** When `DEEPSEEK_API_KEY` is unset or DeepSeek/URL fetch fails, deterministic keyword matching against `skills.json` returns valid candidate skills with `fallbackUsed = true`.

### FR-2: Gap Analysis with 0.0–1.0 Similarity Scoring
- **FR-2.1:** `GET /api/profiles/{id}/gaps` traverses `skills.json` `parent_id` chains to surface missing prerequisites and target skills.
- **FR-2.2:** Each `GapSkill` includes `similarityScore` in `[0.0, 1.0]` and `similarityReason`:
  - `1.0` if already known (not in missing list).
  - Higher similarity (`0.55–0.85`) when the user knows a direct parent, child, or sibling in `skills.json` (weighted by proficiency level).
  - Lower baseline (`0.10–0.25`) when no related skill is present in the user's current profile.
- **FR-2.3:** `POST /api/profiles/{id}/gaps/adjust` allows adding custom skills, removing (`excluded = true`) or restoring gap skills.

### FR-3: Topological Learning Path & DeepSeek Topic Breakdown / Tutor
- **FR-3.1:** `GET /api/profiles/{id}/path` builds a minimal, clean, topologically ordered roadmap (ancestors before children, then custom skills), preserving existing step statuses.
- **FR-3.2:** `POST /api/agent/tutor/{profileId}/{stepId}` breaks the selected skill into 3–5 concrete sub-topics (`title`, `explanation`, `example`, `practiceTask`), tailored to the learner's background and acting as an interactive tutor.
- **FR-3.3 (Fallback):** If DeepSeek fails or is unconfigured, returns structured deterministic sub-topics and practice tasks for the skill.

### FR-4: Progress Check & Replanning
- **FR-4.1:** `PATCH /api/profiles/{id}/path/steps/{stepId}` updates step status (`PENDING`, `IN_PROGRESS`, `DONE`, `SKIPPED`) and recalculates `completionPercent` and `nextStep`.
- **FR-4.2:** Users can also mark/unmark individual sub-topics as completed on a step (`completedSubTopics`).
- **FR-4.3:** `POST /api/profiles/{id}/path/replan` updates goals, marks skills as known, or adds/removes skills while preserving completed steps and recording a human-readable `changeImpactNote` and `changeLog`.

### FR-5: Context-Aware AI Coach
- **FR-5.1:** `POST /api/agent/recommend` injects the learner's saved profile, 0–1 gap scores, active path, and progress into DeepSeek so responses are grounded in state rather than generic chat.
- **FR-5.2 (Fallback):** Always returns HTTP 200 with a valid `AgentPlanResponse` (`source = "fallback"`, `fallbackUsed = true`) when DeepSeek is unavailable or returns invalid JSON.

---

## 4. Non-Functional Requirements
- **NFR-1 (Security):** No API keys, tokens, or `.env` files in repo, logs, or persisted JSON.
- **NFR-2 (Runtime):** JVM 11 compatible, single-command local start (`./gradlew run`).
- **NFR-3 (Testing):** Unit + Ktor `testApplication` integration tests with `MockEngine` covering both DeepSeek success and failure/fallback paths.

---

## 5. Candidate Extensions (Backlog)
- Interactive visual skill-graph explorer in Web UI.
- Exportable Markdown/JSON study plan.
- Short comprehension quiz per completed step.
