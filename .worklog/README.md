# Work log

Record the decisions that shaped your solution, and why you made them. Pick real choices you had to weigh, not every small step. Judges and reviewers read this alongside your code, demo and agent files.

Keep it short: a few lines per field is enough. Don't put your name or other personal details in this file.

## Linking decisions to your git history

Every decision must be traceable in your commits. Follow these three rules:

1. **Give each decision an ID**: `D1`, `D2`, `D3`, and so on, in the order you make them.
2. **Log it when you make it.** Add the entry to this file in the same commit as the first code that carries the decision out, or in an earlier commit. Don't write the log at the end.
3. **Tag every commit that carries the decision out** with a trailer on the last line of the commit message:

   ```
   Add retry wrapper for outbound HTTP calls

   Decision: D4
   ```

   A commit that carries out more than one decision gets one trailer line per decision.

Don't squash, rebase or force-push your history, because that removes the link between this log and your code.

## About your build

| | |
|---|---|
| Stack you built in | Kotlin + Ktor (JVM 11, Gradle) |
| Interface (API, CLI, UI, other) | REST API + Web UI |
| Coding agent(s) and model(s) | Antigravity |
| LLM used in the agent feature | DeepSeek (`deepseek-chat`) with deterministic fallback |
| Extensions built, if any | Interactive AI Tutor, Code Playground, Quick Check Quiz, CV/PDF/URL Extractor, Cross-Stack Bridges, `SwitchableLlmProvider` live resilience tester |

## Decisions

### D1. Build with Kotlin + Ktor REST API, embedded Web UI, and DeepSeek agent

- **When:** day 1
- **Area:** architecture
- **Context:** We need to build a Learning Path Planner with 5 core capabilities (skill profile, gap analysis on `skills.json`, learning path generation, progress check/replanning, and an LLM/agent feature with failure resilience) in an unfamiliar stack.
- **Options considered:** (1) Kotlin + Ktor REST backend serving an embedded static Web UI with DeepSeek API integration; (2) Kotlin CLI-only app; (3) Separate backend and Node.js frontend repo.
- **Choice:** Single-deployable Kotlin + Ktor (Netty) REST service that serves a clean vanilla HTML/CSS/JS Web UI from `resources/static`, using Ktor CIO client for DeepSeek API calls.
- **Why:** Keeps the entire solution idiomatic to Kotlin/Ktor with zero frontend build toolchain overhead, while delivering an interactive visual demo of the skill graph, learning path, and AI agent responses. Trade-off: vanilla JS UI instead of a component framework, which is simpler to maintain for a 5-day build.
- **Agent's role:** Asked the agent to establish `AGENTS.md`, log `D1` here, and scaffold the Kotlin + Ktor Gradle project.
- **Commits:** `58cb8b2`, `63a7528` (tagged `Decision: D1`)
- **Looking back:** Clean, self-contained architecture that lets us focus on domain logic and Ktor idioms.

### D2. Formalize standards, requirements, project skills, and Static vs. DeepSeek split

- **When:** day 2
- **Area:** architecture, tooling, testing, agent setup
- **Context:** After Day 1's initial scaffold, we needed clear requirements, coding/testing standards, project-local agent skills, and a sharp boundary between deterministic graph logic and DeepSeek personalization.
- **Options considered:** (1) Keep adding ad-hoc features to the Day 1 prototype; (2) Establish `docs/REQUIREMENTS.md`, `.agents/rules/`, `.agents/skills/`, and separate static roadmap/0–1 gap scoring from DeepSeek CV/URL extraction, topic breakdown/tutoring, and context-aware coaching.
- **Choice:** Option 2 — deterministic core for `skills.json` traversal, 0.0–1.0 similarity scoring, topological skeleton, and progress state; DeepSeek for CV/URL skill extraction, sub-topic breakdown/tutoring, and pre-seeded coaching (all with deterministic fallbacks).
- **Why:** Prevents LLM hallucinations on skill IDs/prerequisites, keeps the service fast and reliable offline, and makes agentic engineering practices explicit in the repo.
- **Agent's role:** User steered the 5-stage Static vs. DeepSeek design, enforced explicit commit approval, and reviewed the plan before execution.
- **Commits:** `a6d796b`, `b4a0a10`, `dfe0a70`, `0d18957`, `3c2b180`, `b0c827f` (tagged `Decision: D2`)
- **Looking back:** Starting with explicit requirements and `.agents/` skills makes Day 2+ implementation much cleaner and easier to verify.

### D3. Pluggable LlmProvider abstraction and resilient fallback matrix

- **When:** day 3
- **Area:** architecture, agent setup
- **Context:** We wanted the LLM layer to be swappable (DeepSeek by default, but easy to switch to OpenAI/Groq/Ollama or another REST provider) and guaranteed to fall back cleanly when unconfigured or failing.
- **Options considered:** (1) Keep DeepSeek hardcoded inside `DeepSeekAgentService`; (2) Introduce an `LlmProvider` interface with an `OpenAiCompatibleLlmProvider` REST adapter and document explicit fallbacks for all 3 AI features.
- **Choice:** Option 2 — `LlmProvider` interface + `OpenAiCompatibleLlmProvider` configured via env vars (`LLM_PROVIDER`, `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL`, with `DEEPSEEK_*` defaults), plus deterministic fallbacks for CV/PDF extraction, AI Tutor, and AI Coach.
- **Why:** Decouples prompt/JSON/fallback logic from vendor HTTP details and guarantees offline usability. Trade-off: adds one small abstraction layer and Apache PDFBox for `.pdf` text extraction.
- **Agent's role:** Designed `docs/LLM_ARCHITECTURE.md` and the fallback matrix with user review before implementation.
- **Commits:** `399d9c1`, `a0707a7`, `58f255e` (tagged `Decision: D3`)
- **Looking back:** Clean separation that makes swapping models or testing failures with `MockEngine` trivial.

### D4. Game-like Quest UX, 2-step onboarding, per-user JSON files, and cross-stack bridges

- **When:** day 4
- **Area:** interface, data, architecture
- **Context:** The initial UI felt too much like a dense developer dashboard (430px right drawer, stacked lists, single-screen profile+goal modal, single `store.json`, and gaps limited strictly to `skills.json` parents).
- **Options considered:** (1) Keep tweaking the 2-column dashboard layout; (2) Redesign into a 2-step onboarding wizard (known skills -> target stacks + confirm), per-user JSON files (`data/users/<id>.json`), cross-stack ecosystem bridge recommendations, a top Matrix AI compute bar, and a full-screen game Quest Map with a centered single-quest modal.
- **Choice:** Option 2 — separate per-user files storing known skills before goals and path; 2-step onboarding with confirmation; cross-stack bridge recommendations (static + LLM); Matrix AI animation bar; full-screen Quest Map with zero right-side drawer.
- **Why:** Reduces visual overwhelm so learners immediately see a playable game path while surfacing real ecosystem equivalents (e.g. `C#/.NET -> Kotlin` recommending Gradle/Ktor/Coroutines).
- **Agent's role:** User defined all 5 UX & storage requirements and approved the implementation plan before coding.
- **Commits:** `1269250`, `6edb676` (tagged `Decision: D4`)
- **Looking back:** Cleaner separation of concerns in both storage and UI flow.

### D5. Interactive AI Tutor, Code Playground, mobile-first 3-step UI, AI guardrails, and `SwitchableLlmProvider`

- **When:** day 5
- **Area:** interface, agent setup, architecture, testing
- **Context:** Learners needed an active way to learn and practice each topic, a simpler mobile-friendly UI, stronger protection against malformed/empty LLM replies, unified learner/chat context across prompts, and an easy live way to test `No LLM` / `Broken LLM` / `OK LLM` resilience.
- **Options considered:** (1) Static reading cards + ad-hoc inline prompts; (2) 3-step guided lesson sheet (`Learn` -> `Try Code` -> `Quiz`) with collapsible `Ask AI` chat drawer, centralized `AgentPromptSkills` + canonical Profile Brief + chat history, strict JSON/semantic guardrails, and a `SwitchableLlmProvider` decorator (`NoLlmProvider` / `BrokenLlmProvider` / live) keeping `DeepSeekAgentService` free of test logic.
- **Choice:** Option 2 — mobile-first 3-tab UI (`Learn` / `Skills` / `Coach`), `/api/agent/teach`, `/api/agent/playground`, `/api/agent/quiz`, `/api/agent/mode`, `AgentPromptSkills`, `SwitchableLlmProvider`, and 17 automated tests covering CRUD, 400/404, malformed/empty LLM fallbacks, and live mode switching.
- **Why:** Turns the roadmap into a safe hands-on learning studio while proving LLM failure resilience both in automated tests and live in the UI without polluting core domain/agent services.
- **Agent's role:** User drove the Swift Playgrounds-style lab, mobile-first UX simplification, `SwitchableLlmProvider` abstraction, and factual (non-hardcoded) prompt skills.
- **Commits:** `520245e`, `e7beedc`, `db53e37`, `765ee17`, `290bb2a`, `d75d9b6` (tagged `Decision: D5`)
- **Looking back:** Clean, cohesive finish with 17/17 passing tests and verifiable live resilience.

## Anything else

- `DEEPSEEK_API_KEY` (and optional `LLM_API_KEY` / `LLM_BASE_URL` / `LLM_MODEL`) are read strictly from environment variables; no secrets are stored in the repo.
- **Planned idiomatic polish & docs backlog:**
  1. Document `ProfileStorageRepository` (`data/store.json`) in `docs/PERSISTENCE.md`.
  2. Replace `"not found"` string matching in `StatusPages` with typed `ResourceNotFoundException` / `ValidationException`.
  3. Use atomic temp-file + `Files.move(..., REPLACE_EXISTING)` in `ProfileStorageRepository.persistToDisk()`.
  4. Close Ktor `HttpClient` instances cleanly on `ApplicationStopped`.
