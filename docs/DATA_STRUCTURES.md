# Data Structures & Unified JSON Contracts

This document defines the canonical data structures shared between **static metadata (`skill_metadata.json`)**, **domain services**, and **DeepSeek LLM JSON responses**. Using identical structs ensures zero schema mismatch between offline fallbacks and live LLM outputs.

---

## 1. Existing Skill Taxonomy (`src/main/resources/skills.json`)

```json
{
  "id": 56,
  "name": "Java",
  "parent_id": null
}
```

- `skills.json` remains the immutable source of truth for skill IDs, names, and `parent_id` prerequisite edges (100 skills).

---

## 2. Static Skill Metadata Catalog (`src/main/resources/skill_metadata.json`)

Each entry enriches a skill from `skills.json` with universal concept tags (for cross-skill 0.0–1.0 similarity) and canonical core topics (for static roadmap breakdowns and LLM grounding).

### Schema (`SkillMetadataEntry`)

```json
{
  "skillId": 107,
  "name": "C#",
  "category": "language",
  "conceptTags": ["oop", "static-typing", "polymorphism", "async-parallel", "memory-gc", "backend"],
  "coreTopics": [
    {
      "title": "Variables, Value vs Reference Types & Type System",
      "explanation": "Understand stack vs heap allocation, structs vs classes, nullable types, and generics.",
      "example": "record UserDto(int Id, string Name); // immutable reference type",
      "practiceTask": "Model a small domain DTO hierarchy using records, structs, and nullable annotations."
    },
    {
      "title": "OOP, Interfaces & Polymorphism",
      "explanation": "Design decoupled components using interfaces, abstract classes, and runtime dispatch.",
      "example": "public interface INotifier { Task SendAsync(string msg); }",
      "practiceTask": "Implement two INotifier strategies and switch them via dependency injection."
    },
    {
      "title": "Async/Await & Parallel Processing",
      "explanation": "Use Task, async/await, and Parallel/Channels safely without deadlocks.",
      "example": "await Task.WhenAll(fetchUsersTask, fetchOrdersTask);",
      "practiceTask": "Run 3 independent I/O tasks concurrently with CancellationToken timeout."
    },
    {
      "title": "Memory Management, GC & LINQ Performance",
      "explanation": "Reason about garbage collection generations, IDisposable, Span<T>, and deferred LINQ execution.",
      "example": "using var stream = File.OpenRead(path);",
      "practiceTask": "Profile a LINQ pipeline and eliminate unnecessary ToList() allocations."
    }
  ]
}
```

### Inheritance Rule for Child Skills
If a skill in `skills.json` does not have an explicit entry in `skill_metadata.json`:
1. It inherits `category` and `conceptTags` from its nearest `parent_id` ancestor that has metadata (plus its own lowercase name as a tag).
2. Its fallback `coreTopics` are generated from its `category` template + `parentName` context, ensuring 100% coverage across all 100 skills.

---

## 3. Universal 0.0–1.0 Similarity Formula

For any target `GapSkill` and learner `currentSkills[]`:

1. **Graph Proximity (`graphScore`):**
   - Direct parent known: `0.65`
   - Direct child known: `0.70`
   - Sibling (same `parent_id`) known: `0.55`
   - Transitive ancestor known: `0.45`
   - Otherwise: `0.00`
2. **Universal Concept Tag Overlap (`conceptScore`):**
   - Compute max weighted Jaccard similarity between target `conceptTags` and each known skill's `conceptTags`:
     $$\text{Jaccard}(A, B) = \frac{|A \cap B|}{|A \cup B|}$$
   - Scaled to `[0.0, 0.75]` + proficiency bonus (`BEGINNER +0.05`, `INTERMEDIATE +0.10`, `ADVANCED +0.15`).
3. **Combined Score:**
   - `similarityScore = clamp(max(graphScore + levelBonus, conceptScore), 0.10, 0.95)` (rounded to 2 decimal places).
   - Example: `Java` (ADVANCED) → `C#` shares `["oop", "static-typing", "polymorphism", "async-parallel", "memory-gc", "backend"]` → `~0.80` even though neither is the other's `parent_id`.

---

## 4. Unified LLM & Fallback JSON Contracts

DeepSeek prompts must request **the exact same JSON shapes** used by static fallbacks and REST DTOs.

### 4.1 Topic Breakdown / AI Tutor (`SubTopicLesson` & `TopicBreakdownResponse`)
- **Static source:** `SkillMetadataEntry.coreTopics`
- **DeepSeek output JSON:**
```json
{
  "summary": "2-sentence overview tailored to the learner's background and similarity score",
  "subTopics": [
    {
      "title": "Sub-topic title",
      "explanation": "Clear 2-3 sentence explanation",
      "example": "Short code snippet or concrete architectural example",
      "practiceTask": "Small hands-on exercise"
    }
  ]
}
```
Notice every item in `subTopics[]` matches `SubTopicLesson` (`title`, `explanation`, `example`, `practiceTask`) 1-to-1 with `SkillMetadataEntry.coreTopics[]`.

### 4.2 CV / URL Skill Extraction (`ExtractedProfileDraft`)
```json
{
  "experienceSummary": "1-2 sentence summary",
  "skills": [
    { "name": "SkillName", "level": "BEGINNER|INTERMEDIATE|ADVANCED", "yearsExperience": 2.0 }
  ]
}
```

### 4.3 Context-Aware Coach (`AgentPlanResponse`)
```json
{
  "summary": "2-3 sentence coaching overview grounded in profile, 0-1 gap scores, and progress",
  "advice": [
    {
      "skillName": "Skill name",
      "whyItMatters": "1 sentence tied to the user's goal",
      "miniProject": "Concrete hands-on mini-project",
      "resources": ["Official docs or practice idea"]
    }
  ]
}
```
