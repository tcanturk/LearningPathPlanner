# Learning Path Planner (SkillPath)

Built with **Kotlin + Ktor (JVM 11, Gradle)**, **REST API**, a **mobile-first embedded Web UI**, and a **pluggable LLM agent layer** (DeepSeek `deepseek-chat` by default) with strict output guardrails and deterministic offline fallbacks.

## Core Capabilities

1. **Skill Profile & Onboarding**: 2-step profile wizard with 1-user-1-profile session flow, per-user JSON storage (`data/users/<id>.json`), and optional CV / PDF / URL skill extraction.
2. **Gap Analysis & Cross-Stack Bridges**: Traverses the 100-skill `skills.json` prerequisite graph (`parent_id`), computes universal 0.0–1.0 similarity scores (graph proximity + concept-tag overlap), suggests cross-stack ecosystem bridges (e.g., `C#/.NET → Kotlin` suggests `Gradle`, `Ktor / Coroutines`), and supports adding custom skills or removing/restoring gap items.
3. **Interactive Learning Path**: Topologically ordered units and branching sub-topics rendered as a Duolingo/Mimo-style single-column winding path with prerequisite locking, inline sub-step splitting, and a 3-step guided lesson sheet (`1 Learn` → `2 Try Code / Practice` → `3 Quiz`).
4. **Progress Check & Replanning**: Tracks step and sub-topic completion (`DONE`, `IN_PROGRESS`, `SKIPPED`, `PENDING`), XP/progress percentage, next unlocked step, and goal/skill replanning while preserving completed work.
5. **Resilient AI Agent Layer (`LlmProvider` + Guardrails + Fallback)**:
   - Pluggable `LlmProvider` (`OpenAiCompatibleLlmProvider` supporting DeepSeek, OpenAI, Groq, Ollama, etc.) + task-focused `AgentPromptSkills` + canonical `LEARNER PROFILE BRIEF` + multi-turn chat history.
   - Interactive **AI Tutor** (`Ask AI` drawer), **Swift Playgrounds-style Code Playground** evaluator, **Quick Check Quiz**, **Gap Insights**, **Roadmap Refiner**, **Sub-Step Splitter**, and **AI Coach**.
   - Strict JSON & semantic guardrails + deterministic offline fallbacks on missing API key, HTTP errors, timeouts, or malformed/empty LLM responses.
   - Top-bar **`No LLM` | `Broken LLM` | `OK LLM`** live test switcher powered by the `SwitchableLlmProvider` decorator (zero test logic inside core services).

## Running Locally

### Prerequisites
- JDK 11+
- *(Optional)* `DEEPSEEK_API_KEY` (or `LLM_PROVIDER`, `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL`) via environment variables or a local `.env` file. Runs fully offline with deterministic fallbacks if omitted.

### Start the Server

```bash
export DEEPSEEK_API_KEY="your-deepseek-key" # optional
./gradlew run
```

Open [http://localhost:8080](http://localhost:8080) in your browser.

### Run Automated Tests (17 Tests)

```bash
./gradlew test
```

## REST API Overview

### Skills, Profiles, Gaps & Path
- `GET /api/health` — Service health check
- `GET /api/skills` — List all 100 skills with metadata and categories
- `GET /api/profiles` / `POST /api/profiles` / `GET /api/profiles/{id}` / `PUT /api/profiles/{id}` / `DELETE /api/profiles/{id}`
- `GET /api/profiles/{id}/gaps` / `POST /api/profiles/{id}/gaps/adjust`
- `GET /api/profiles/{id}/path` (`?rebuild=true`)
- `PATCH /api/profiles/{id}/path/steps/{stepId}`
- `POST /api/profiles/{id}/path/replan`

### AI Agent Endpoints (All with Deterministic Fallbacks)
- `GET /api/agent/status` — Current LLM status, provider, model, and test mode
- `POST /api/agent/mode` — Switch live test mode (`OK`, `BROKEN`, `NO_LLM`) via `SwitchableLlmProvider`
- `POST /api/agent/extract-skills` / `POST /api/agent/extract-cv` — Extract skills from CV text, URL, or `.pdf`/`.txt` upload
- `POST /api/agent/gap-insights/{profileId}` — AI gap analysis & ecosystem bridge suggestions
- `POST /api/agent/roadmap/{profileId}` — AI hours & milestone refinement
- `POST /api/agent/tutor/{profileId}/{stepId}` — Split topic into tracked sub-steps
- `POST /api/agent/teach/{profileId}/{stepId}` — Interactive stack-analogy tutor & multi-turn Q&A
- `POST /api/agent/playground/{profileId}/{stepId}` — Safe code playground evaluator & simulated console output
- `POST /api/agent/quiz/{profileId}/{stepId}` — 2-question comprehension check
- `POST /api/agent/recommend` — Context-aware multi-turn AI Learning Coach
