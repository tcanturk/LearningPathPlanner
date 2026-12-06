# LLM Architecture, Provider Abstraction & Fallback Matrix

This document defines the pluggable **LLM Provider** architecture, the three LLM-powered capabilities in **Learning Path Quest**, and the deterministic fallback behavior when an LLM key is absent or an API call fails.

---

## 1. Pluggable `LlmProvider` Architecture

Instead of coupling business logic to DeepSeek directly, all LLM calls go through a single interface:

```kotlin
interface LlmProvider {
    val providerName: String
    val modelName: String
    fun isConfigured(): Boolean
    suspend fun completeJson(systemPrompt: String, userPrompt: String): String
}
```

### Default Adapter: `OpenAiCompatibleLlmProvider`
Most modern LLM providers (DeepSeek, OpenAI, Groq, OpenRouter, Together, Mistral, and local Ollama) share the OpenAI-compatible `POST /chat/completions` REST contract.

A single `OpenAiCompatibleLlmProvider` supports swapping providers via environment variables with **zero code changes**:

| Env Variable | Default | Description |
|---|---|---|
| `LLM_PROVIDER` | `deepseek` | Display name (`deepseek`, `openai`, `groq`, `ollama`, etc.) |
| `LLM_BASE_URL` | `https://api.deepseek.com` | Base URL (`DEEPSEEK_BASE_URL` also supported) |
| `LLM_API_KEY` | *(empty)* | API key (`DEEPSEEK_API_KEY` also supported) |
| `LLM_MODEL` | `deepseek-chat` | Model identifier |

To add a provider with a different REST format (e.g., Anthropic Messages or native Gemini), implement `LlmProvider` and inject it in `Application.kt` — `LearningPathAgentService`, routes, and fallbacks remain untouched.

---

## 2. LLM Capabilities Across All 4 Stages (+ Deterministic Fallbacks)

Every AI endpoint returns **HTTP 200** with `fallbackUsed: Boolean` and `fallbackReason: String?` so the application remains 100% functional offline or under API failure.

| Stage & Endpoint | Live LLM Behavior | Deterministic Fallback (No Key / Error / Bad JSON) |
|---|---|---|
| **1. Skill Detection (CV / PDF / URL)**<br>`POST /api/agent/extract-skills` | Parses pasted text, fetched webpage text, or uploaded `.pdf`/`.md`/`.txt` text into `experienceSummary` + `UserSkillInput[]` mapped to `skills.json` | Scans combined text with boundary-aware keyword matching against all 100 skills in `skills.json` (`source = "fallback"`, `fallbackUsed = true`) |
| **2. AI Gap Analysis**<br>`POST /api/agent/gap-insights/{profileId}` | Enriches deterministic `parent_id` + 0–1 similarity gaps with tailored readiness insights and complementary skill suggestions for the user's goal | Summarizes top high-match vs. new-territory gaps deterministically from 0–1 similarity scores (`source = "fallback"`, `fallbackUsed = true`) |
| **3. AI Roadmap Generation**<br>`POST /api/agent/roadmap/{profileId}` | Refines the topological skeleton with personalized estimated hours, milestone rationale, and optional custom bridge quests | Uses the deterministic topological Quest skeleton & `skill_metadata.json` estimates (`source = "fallback"`, `fallbackUsed = true`) |
| **4. Quest Giver (AI Tutor & Coach)**<br>`POST /api/agent/tutor/{profileId}/{stepId}`<br>`POST /api/agent/recommend` | **Tutor:** Generates tailored sub-topic explanations, code examples, and practice quests.<br>**Coach:** Pre-seeded with profile, 0–1 gaps, and Quest progress for targeted Q&A | **Tutor:** Returns curated `coreTopics` from `skill_metadata.json` (100% coverage).<br>**Coach:** Runs deterministic graph-aware next-quest planner (`fallbackUsed = true`) |

---

## 3. Resilience & Security Invariants

1. **Failure Modes Handled:**
   - Missing or blank API key (`!provider.isConfigured()`)
   - Connect timeout (`8s`) or request timeout (`20s`)
   - Non-2xx HTTP status (`401`, `429`, `500`, `503`)
   - Markdown-fenced or malformed JSON responses
2. **Secret Hygiene:**
   - API keys are read from environment variables only, never persisted to `data/store.json`, and never included in `fallbackReason` or logs.
3. **Unified JSON Contracts:**
   - Both live LLM responses and deterministic fallbacks return identical DTOs (`ExtractedProfileDraft`, `TopicBreakdownResponse`, `AgentPlanResponse`) as defined in `docs/DATA_STRUCTURES.md`.

---

## 4. Web UI Integration & Capability Gating

On startup, the Web UI queries `GET /api/agent/status` (`{ "enabled": Boolean, "provider": String, "model": String }`):

- **When `enabled == false` (`!LlmProvider.isConfigured()`):**
  - All LLM-specific UI controls (**CV/PDF/URL upload & extraction**, **"✨ Deepen with AI Tutor"**, and **"🤖 AI Coach"**) are **hidden** so the user sees a clean, distraction-free static Quest Map.
  - Backend `/api/agent/*` endpoints still return deterministic fallbacks if invoked directly.
- **When `enabled == true` (`LlmProvider.isConfigured()`):**
  1. **Skill Detection (Onboarding Modal):** Shows `.pdf` / `.md` / `.txt` CV upload + text/URL input + **"Extract Skills (AI)"** button populating `UserSkillInput` chips.
  2. **AI Gap Insights (Map Toolbar):** Shows **"✨ AI Gap Insights"** button surfacing tailored readiness notes & complementary skill suggestions (1-click add to map).
  3. **AI Roadmap Refinement (Replan / Generate):** Shows **"✨ AI Refine Roadmap"** option to personalize milestone notes & hours on the topological Quest Map.
  4. **Quest Giver (Detail Drawer & Top HUD):** Shows **"✨ Deepen with AI Tutor"** inside each Quest and **"🤖 Quest Giver / Coach"** in the Top HUD.
