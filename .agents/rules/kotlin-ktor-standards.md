---
trigger: always_on
---

# Kotlin & Ktor Coding Standards

1. **Strict Layering:**
   - `routes/` handles HTTP parsing, parameter validation, and response status codes only. No business logic or graph traversal in routes.
   - `service/` owns deterministic domain logic (`skills.json` traversal, 0–1 similarity scoring, topological sorting, progress calculation, replanning).
   - `repository/` owns `skills.json` loading and persistence.
   - `agent/` owns DeepSeek HTTP calls, prompt construction, JSON parsing, and deterministic fallbacks.
2. **Idiomatic Kotlin:**
   - Prefer `val`, immutable `data class` models with `.copy()`, and `kotlinx.serialization` DTOs.
   - Avoid `!!` (non-null assertions); use `?:` / `let` / explicit `IllegalArgumentException` mapped by `StatusPages`.
   - Keep functions focused and single-purpose with shallow nesting.
3. **Error Handling & Security:**
   - Map `IllegalArgumentException` to `400`/`404` via `StatusPages` using `ApiError`.
   - Never log or persist `DEEPSEEK_API_KEY` or raw Authorization headers.
4. **Git Discipline:**
   - Never run `git commit` or `git push` without explicit user approval.
