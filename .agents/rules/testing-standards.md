---
trigger: always_on
---

# Testing Standards

1. **Test Isolation:**
   - Always use `environment { config = MapApplicationConfig() }` in Ktor `testApplication` when passing a custom `module(...)` to avoid `DuplicatePluginException`.
   - Always pass `ProfileStorageRepository(storageFile = null)` in tests so disk state (`data/store.json`) is never read or mutated.
2. **Required Coverage:**
   - **Graph & Gap Analysis:** Verify `skills.json` loading, `parent_id` prerequisite resolution, 0.0–1.0 similarity score bounds, and custom skill add/remove/restore.
   - **Learning Path & Replan:** Verify topological ordering (prerequisites before child skills), status updates, `nextStep` calculation, and status preservation on replan.
   - **DeepSeek Resilience:** Test every LLM endpoint (skill extraction, topic tutor, coach) with Ktor `MockEngine` for both valid JSON responses (`fallbackUsed == false`) and failure/error/malformed JSON responses (`fallbackUsed == true`).
3. **Verification Gate:**
   - Run `JAVA_HOME=/Library/Java/JavaVirtualMachines/microsoft-11.jdk/Contents/Home ./gradlew test --no-daemon` and confirm 100% pass before presenting work for commit approval.
