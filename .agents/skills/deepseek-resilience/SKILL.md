---
name: deepseek-resilience
description: >-
  Standards for DeepSeek Chat Completions integration (CV/URL skill extraction,
  topic breakdown/tutoring, context-aware coaching), JSON parsing, and deterministic fallbacks.
---

# DeepSeek Resilience Skill

## Guidelines
1. **Environment-Only Credentials:** Read `DEEPSEEK_API_KEY` and `DEEPSEEK_BASE_URL` via injectable providers; never hardcode or log secrets.
2. **Strict JSON Mode:** Request `response_format = { "type": "json_object" }`, strip markdown code fences if present, and parse with `Json { ignoreUnknownKeys = true; isLenient = true }`.
3. **Mandatory Deterministic Fallback:** Every DeepSeek call must catch network/timeout/HTTP/JSON exceptions and return a valid domain response with `fallbackUsed = true` and a sanitized `fallbackReason`.
4. **Testing:** Use Ktor `MockEngine` in `ApplicationTest.kt` to verify both live-JSON parsing and error/malformed-JSON fallback behavior.
