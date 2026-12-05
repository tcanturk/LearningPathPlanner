---
name: learning-path-domain
description: >-
  Domain invariants for skills.json graph traversal, 0.0-1.0 gap similarity scoring,
  topological learning path ordering, and progress/replanning state transitions.
---

# Learning Path Domain Skill

## Invariants
1. **Cycle-Safe Graph Traversal:** Always track a `visited` set when walking `parent_id` ancestors in `SkillGraphRepository`.
2. **0.0–1.0 Similarity Scoring:**
   - Every `GapSkill` has `similarityScore` clamped to `[0.0, 1.0]` and a concise `similarityReason`.
   - Direct parent/child/sibling matches in `skills.json` score higher than unrelated skills, weighted by the learner's proficiency (`BEGINNER`, `INTERMEDIATE`, `ADVANCED`).
3. **Minimal Static Roadmap:** Keep `LearningStep` concise (ordered skill, prerequisites, base hours, status, completed sub-topics). Detailed topic breakdowns belong to the DeepSeek tutor layer.
4. **Status Preservation:** Rebuilding or replanning a path must preserve `DONE`, `IN_PROGRESS`, `SKIPPED`, and `completedSubTopics` for any step that remains in the path, and append a human-readable entry to `changeLog`.
