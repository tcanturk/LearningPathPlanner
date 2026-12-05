# Learning Path Planner

Built with **Kotlin + Ktor (JVM 11, Gradle)**, **REST API**, embedded **Web UI**, and **DeepSeek** AI coaching with deterministic fallback.

## Five Core Capabilities

1. **Skill Profile**: Store learner skills, proficiency levels, years of experience, and learning goals (`ROLE`, `PROJECT`, or `STACK`).
2. **Gap Analysis**: Traverse `skills.json` (`parent_id` prerequisites) to identify missing skills for the goal, with support for adding custom skills and removing/restoring gap items.
3. **Learning Path**: Topologically ordered learning steps (prerequisites before child skills) with estimated hours and milestone notes.
4. **Progress Check & Replanning**: Mark steps `DONE`, `IN_PROGRESS`, `SKIPPED`, or `PENDING`, track completion percentage and what comes next, and replan when goals or known skills change.
5. **Agent Feature (DeepSeek + Fallback)**: Calls DeepSeek (`deepseek-chat`) for personalized coaching, mini-projects, and resources, and automatically falls back to a deterministic graph-aware planner when `DEEPSEEK_API_KEY` is unset or an API call fails.

## Running Locally

### Prerequisites
- JDK 11+
- (Optional) `DEEPSEEK_API_KEY` environment variable for live LLM coaching

### Start the Server

```bash
export DEEPSEEK_API_KEY="your-deepseek-key" # optional; runs with deterministic fallback if omitted
./gradlew run
```

Open [http://localhost:8080](http://localhost:8080) in your browser.

### Run Tests

```bash
./gradlew test
```

## REST API Overview

- `GET /api/skills` — List all 100 skills from `skills.json`
- `GET /api/profiles` / `POST /api/profiles` / `PUT /api/profiles/{id}` / `DELETE /api/profiles/{id}`
- `GET /api/profiles/{id}/gaps` / `POST /api/profiles/{id}/gaps/adjust`
- `GET /api/profiles/{id}/path` (`?rebuild=true`)
- `PATCH /api/profiles/{id}/path/steps/{stepId}`
- `POST /api/profiles/{id}/path/replan`
- `POST /api/agent/recommend`
