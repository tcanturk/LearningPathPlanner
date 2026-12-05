# UI/UX Requirements & Quest Map Flow Specification

Designed with `agency-ui-designer` and `agency-ux-architect` principles: **Web App shell**, **CSS design tokens**, **WCAG AA contrast**, **progressive disclosure**, and a **game-like Quest Map** built directly on top of the static `skills.json` hierarchy and `skill_metadata.json` catalog (with LLM features layered cleanly on top later).

---

## 1. Visual Design System & Color Coding

### Layout Architecture (Web App Shell)
Instead of a long vertical form page, the UI uses a focused **4-zone Web App layout**:
1. **Top HUD Bar (Always Visible):** Profile switcher, Overall Progress Bar (`X%` + `Done / Total Quests`), **Next Quest** quick-jump pill, **Edit Profile / Upload CV**, **Replan Goal**, and Theme Toggle (Dark/Light).
2. **Quest Map Canvas (Primary Workspace):** Hierarchical, connected node graph organized by `skills.json` `parent_id` depth and topological order (Foundations → Core → Specialization).
3. **Quest Detail Drawer (Slide-over on Node Click):** Displays the selected skill's similarity score, prerequisites, sub-topic checklist (`coreTopics` from `skill_metadata.json`), code examples, practice tasks, and status controls.
4. **Onboarding / Profile Modal:** Clean card/wizard for initial profile creation, **PDF / Markdown (`.pdf`, `.md`, `.txt`) CV upload**, and target stack selection.

### Similarity & Status Color Palette
Every Quest Node on the map uses a clear semantic border + badge color:

| State / Similarity | Color Token | Meaning |
|---|---|---|
| **High Similarity (`>= 0.65`)** | Emerald (`#10b981`) | Strong overlap with current skills — fast ramp-up |
| **Medium Similarity (`0.35 – 0.64`)** | Amber (`#f59e0b`) | Related concepts — moderate effort |
| **New Territory (`< 0.35`)** | Indigo (`#6366f1`) | Unfamiliar domain — start from fundamentals |
| **In Progress** | Cyan (`#06b6d4`) | Active quest currently being studied |
| **Completed (`DONE`)** | Green/Gold (`#22c55e`) | Quest completed |
| **Skipped / Excluded** | Slate (`#64748b`) | Intentionally skipped or removed from path |

---

## 2. User Flows (Step-by-Step)

### Flow 1: Onboarding & Unified Manual Skill Entry (Modal / Opening Card)
1. On first visit (or when clicking **+ New Profile** / **Edit Profile**), a centered **Profile Card Modal** opens.
2. **Unified Skill Picker & Entry Structure (`UserSkillInput`):**
   - Both **Current Skills** and **Target Goal Skills** share one unified, searchable skill-picker component backed by `skills.json` + `skill_metadata.json` (`skillId`, `name`, `category`).
   - For each current skill, the user sets `level` (`BEGINNER` / `INTERMEDIATE` / `ADVANCED`) and `yearsExperience` using the same structured chip/row format.
   - *(LLM Phase Later)*: PDF/CV/URL auto-extraction will populate this exact same `UserSkillInput[]` structure when the LLM layer is enabled.
3. **Target Stack & Goal Selection:**
   - User chooses Goal Type (`ROLE`, `PROJECT`, `STACK`), enters a Goal Title, and picks target stacks from the shared skill picker.
4. Clicking **"Generate Quest Map"** saves the profile, computes Gap Analysis + 0–1 similarity scores, builds the topological path, closes the modal, and reveals the **Quest Map**.

### Flow 2: Hierarchical Quest Map (Static Roadmap Visualization)
1. **Not Flat:** Nodes are grouped into **Quest Tiers** based on `skills.json` `parent_id` depth (e.g., Tier 1: `SQL`, `JavaScript`, `Docker` → Tier 2: `PostgreSQL`, `Node.js` → Tier 3: `Next.js`), with SVG connector lines linking prerequisites to child quests.
2. **Node Card Contents (Clean & Scannable):**
   - Quest number (`Q1`, `Q2`, ...)
   - Skill Name & Category tag
   - **Color-coded Similarity Badge** (e.g. `77% match`)
   - Sub-topic progress pill (`2/4 topics`)
   - Status indicator (`Ready`, `In Progress`, `Done`, `Skipped`)
3. **Map Controls:**
   - `+ Add Custom Quest` input to add extra skills directly to the gap/quest map.
   - Filter/toggle to show or restore excluded/skipped skills.

### Flow 3: Quest Detail Drawer (Click Any Node)
1. Clicking any Quest Node slides open the **Quest Detail Drawer** on the right without losing map context.
2. **Drawer Contents:**
   - **Header:** Skill Name, Similarity Score (`0.00–1.00`) + `similarityReason`, Estimated Hours, Target Level.
   - **Prerequisites:** Clickable pills for `parent_id` ancestors.
   - **Sub-Topic Breakdown (Static First):** Renders `coreTopics` from `skill_metadata.json` as an interactive accordion/checklist:
     - Checkbox to mark sub-topic complete (persisted via `PATCH /api/profiles/{id}/path/steps/{stepId}` with `completedSubTopics`).
     - Clear explanation, code/architecture example, and hands-on `practiceTask`.
   - **Quest Actions:** `Start Quest`, `Complete Quest`, `Skip Quest`, `Remove from Map`.
   - *(Future / Optional AI Button)*: `"Deepen with AI Tutor"` button inside the drawer when LLM mode is enabled.

### Flow 4: Main Screen Progress & Replanning
1. **Top HUD Progress:** Updates live whenever a sub-topic checkbox or Quest status changes (`completionPercent`, `Done / Total`, and `Next Quest` button).
2. **Replan Modal / Bar:** Clicking **Replan Goal** lets the user pivot their goal title/target stacks or mark newly learned skills as known, immediately updating the Quest Map while preserving completed quests and logging the change impact.

---

## 3. Implementation Scope (Static-First UI Milestone)

For the immediate UI milestone (without requiring LLM calls):
1. Enrich `LearningStep` / `GET /api/profiles/{id}/path` with `parentId`, `category`, `similarityScore`, `similarityReason`, and `coreTopics` (from `skill_metadata.json`) so the Quest Map and Detail Drawer render instantaneously with zero LLM dependency.
2. Rebuild `src/main/resources/static/` (`index.html`, `styles.css`, `app.js`) into the **Web App + Onboarding Modal (Unified Skill Picker) + Hierarchical Quest Map + Detail Drawer** experience described above.
3. Keep existing DeepSeek endpoints (`/api/agent/*`) intact so PDF/CV extraction, AI Tutor, and AI Coach plug into the exact same UI shell in the LLM phase.
