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
| Extensions built, if any | |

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
- **Commits:** *(tagged `Decision: D2`)*
- **Looking back:** Starting with explicit requirements and `.agents/` skills makes Day 2+ implementation much cleaner and easier to verify.

## Anything else

- `DEEPSEEK_API_KEY` is read strictly from environment variables; no secrets are stored in the repo.
