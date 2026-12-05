# AGENTS.md

Project instructions for AI coding agents working in this repository.

## Stack & Environment

- **Language & Runtime:** Kotlin (JVM 11 target)
- **Framework:** Ktor 2.3.x (Netty engine, `ContentNegotiation` with `kotlinx.serialization`, `CallLogging`, `StatusPages`, static resources)
- **HTTP Client (LLM):** Ktor CIO client calling DeepSeek Chat Completions API (`https://api.deepseek.com/chat/completions`, model `deepseek-chat`)
- **Build Tool:** Gradle (Kotlin DSL) with Gradle Wrapper (`./gradlew`)
- **Frontend:** Vanilla HTML/CSS/JS served from `src/main/resources/static/`
- **Testing:** `ktor-server-tests-jvm` + `kotlin.test` + JUnit 5

## Project Structure

- `src/main/kotlin/com/learningpath/`
  - `Application.kt` — Ktor module wiring, plugins, static & API routing
  - `model/` — Serializable domain models and API DTOs
  - `repository/` — `skills.json` loader and JSON-backed profile/path persistence
  - `service/` — Core business logic (profile management, skill graph gap analysis, topological learning path builder, progress tracking & replanning)
  - `agent/` — DeepSeek LLM client, prompt builder, response parser, and deterministic fallback
  - `routes/` — REST endpoint definitions
- `src/main/resources/` — `skills.json`, `application.conf`, and `static/` Web UI assets
- `src/test/kotlin/` — Automated unit and Ktor route tests

## Decision Log & Git Rules

Follow `.worklog/README.md` strictly:
1. Record every significant technical decision as `D1`, `D2`, `D3`, ... in `.worklog/README.md` when the decision is made.
2. Add a `Decision: D<N>` trailer on the last line of every commit message that implements that decision (one trailer line per decision if multiple apply).
3. Never squash, rebase, or force-push git history.
4. Keep `.worklog/README.md` under 200 lines and free of personal details.

## Security & Secrets

- Never commit API keys, tokens, or `.env` files.
- Read `DEEPSEEK_API_KEY` (and optional `DEEPSEEK_BASE_URL` / `PORT`) from environment variables only.
- The application must start and remain fully usable when `DEEPSEEK_API_KEY` is unset or when the DeepSeek API fails, using a deterministic fallback.

## Verification

- Run `./gradlew test` and ensure all tests pass before committing code changes.
- Verify the server starts and serves both REST endpoints and the Web UI cleanly.
