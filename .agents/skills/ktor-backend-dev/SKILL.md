---
name: ktor-backend-dev
description: >-
  Project-specific guide for adding or modifying Ktor REST endpoints, DTOs,
  ContentNegotiation models, and StatusPages error handling in LearningPathPlanner.
---

# Ktor Backend Development Skill

## Workflow
1. **Define DTOs** in `src/main/kotlin/com/learningpath/model/Models.kt` using `@Serializable` `data class`es with sensible defaults.
2. **Implement logic** in `LearningPathService` or `DeepSeekAgentService` — never inside `ApiRoutes.kt`.
3. **Wire routes** in `src/main/kotlin/com/learningpath/routes/ApiRoutes.kt` under `/api`.
   - Validate path parameters and return `400` / `404` with `ApiError`.
   - Let `StatusPages` map `IllegalArgumentException` cleanly.
4. **Verify** with Ktor `testApplication` in `src/test/kotlin/com/learningpath/ApplicationTest.kt` using `MapApplicationConfig()` and `ProfileStorageRepository(storageFile = null)`.
