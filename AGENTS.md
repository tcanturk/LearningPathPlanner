# AGENTS.md

Project instructions for AI coding agents working in this repository.

## Stack & Environment

- **Language & Runtime:** Kotlin (JVM 11 target)
- **Framework:** Ktor 2.3.x (Netty engine, `ContentNegotiation` with `kotlinx.serialization`, `CallLogging`, `StatusPages`, static resources)
- **HTTP Client (LLM):** Ktor CIO client calling DeepSeek Chat Completions API (`https://api.deepseek.com/chat/completions`, model `deepseek-chat`)
- **Build Tool:** Gradle (Kotlin DSL) with Gradle Wrapper (`./gradlew`)
- **Frontend:** Vanilla HTML/CSS/JS served from `src/main/resources/static/`
- **Testing:** `ktor-server-tests-jvm` + `kotlin.test` + JUnit 5

## Project Standards & Customizations

- **Requirements & Architecture:** [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md)
- **Workspace Rules:** `.agents/rules/kotlin-ktor-standards.md`, `.agents/rules/testing-standards.md`
- **Workspace Skills:** `.agents/skills/` (`ktor-backend-dev`, `learning-path-domain`, `deepseek-resilience`, `qa-verifier`)

## Project Structure

- `src/main/kotlin/com/learningpath/`
  - `Application.kt` — Ktor module wiring, plugins, static & API routing
  - `model/` — Serializable domain models and API DTOs
  - `repository/` — `skills.json` loader and JSON-backed profile/path persistence
  - `service/` — Core deterministic logic (profile management, 0–1 gap similarity & graph traversal, topological learning path skeleton, progress tracking & replanning)
  - `agent/` — DeepSeek LLM client (CV/URL skill extraction, topic breakdown/tutoring, context-aware coaching) and deterministic fallbacks
  - `routes/` — REST endpoint definitions
- `src/main/resources/` — `skills.json`, `application.conf`, and `static/` Web UI assets
- `src/test/kotlin/` — Automated unit and Ktor route tests

## Decision Log & Git Rules

Follow `.worklog/README.md` strictly:
1. **Never commit without explicit user approval.** Before committing, present the proposed commit message and `.worklog/README.md` entry to the user for review.
2. Record each day's/major technical decision as `D1`, `D2`, `D3`, ... in `.worklog/README.md` when the decision is made.
3. Add a `Decision: D<N>` trailer on the last line of every commit message that implements that decision (one trailer line per decision if multiple apply).
4. Never squash, rebase, or force-push git history.
5. Keep `.worklog/README.md` under 200 lines and free of personal details.

## Security & Secrets

- Never commit API keys, tokens, or `.env` files.
- Read `DEEPSEEK_API_KEY` (and optional `DEEPSEEK_BASE_URL` / `PORT`) from environment variables only.
- The application must start and remain fully usable when `DEEPSEEK_API_KEY` is unset or when the DeepSeek API fails, using deterministic fallbacks.

## Verification

- Run `JAVA_HOME=/Library/Java/JavaVirtualMachines/microsoft-11.jdk/Contents/Home ./gradlew test --no-daemon` and ensure all tests pass before proposing a commit.
- Verify the server starts and serves both REST endpoints and the Web UI cleanly.
