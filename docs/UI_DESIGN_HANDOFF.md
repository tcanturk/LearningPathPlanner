# UI Design Handoff Document — SkillQuest (Learning Path Planner)

Use this specification to design/generate visual mockups for every screen in **SkillQuest**. The product should feel like a **polished, motivating game / interactive adventure (Duolingo × RPG Skill Tree)** — never a cluttered developer admin panel.

---

## 1. Visual Direction & Design Tokens

- **Tone & Vibe:** Playful, encouraging, focused, high-craft game UI (inspired by Duolingo's learning path + clean modern RPG skill trees). Clear whitespace, 1 primary action per card, zero walls of text.
- **Color Semantics (Used consistently across nodes, badges, and progress):**
  - **High Similarity / Close Match (`>= 65%`):** Emerald Green (`#10b981`) — *"Quick win from your current skills"*
  - **Medium Similarity / Related (`35% – 64%`):** Warm Amber (`#f59e0b`) — *"Transferable concepts"*
  - **New Territory (`< 35%`):** Indigo / Violet (`#6366f1`) — *"Fresh domain"*
  - **Next / Active Quest:** Cyan / Sky Blue (`#38bdf8`) with subtle glow/pulse
  - **Completed / Mastered:** Bright Green / Gold (`#22c55e` / `#facc15`)
  - **Locked (Prerequisite incomplete):** Muted Slate (`#334155`) with lock icon
  - **AI Compute Telemetry (Matrix Bar):** Deep Matrix Green (`#042414` background, `#4ade80` glowing glyphs/spinner)

---

## 2. Screen & Component Inventory (5 Views + 1 Persistent Bar)

### View 0 (Persistent Top Bar): Matrix AI Compute Bar + Game HUD
**Always visible at the top of the app:**
1. **Top Matrix AI Compute Bar** *(only shown when an LLM is configured)*:
   - **Idle state:** Slim dark green telemetry strip (`AI ENGINE ONLINE · DEEPSEEK-CHAT`).
   - **Active state (whenever AI is computing):** Expands smoothly with an animated Matrix-style glyph stream / spinning machine core on the left, plus a bold operation label underneath (e.g., `ANALYZING SKILL GAPS & ECOSYSTEM BRIDGES...`, `GENERATING QUEST SUB-TASKS...`).
2. **Main Game HUD (below Matrix bar):**
   - Left: Brand Crest + App Name (`SkillQuest`) + Active Goal title (`Quest: Kotlin Backend Engineer`).
   - Center: **Global Progress Bar**, **Total XP (`125 XP · 45%`)**, **Quests Done (`5 / 11 Quests`)**, and a glowing **`Play Next ▶`** button.
   - Right: Hero Switcher dropdown, **`+ New Hero`**, **`Edit Hero`**, **`Replan`**, **`🤖 Quest Giver`** *(AI only)*, Theme Toggle (`Dark / Light`).

---

### View 1: Onboarding Step 1 — "Who Are You? (Known Skills)"
**Purpose:** Gather *only* what the learner already knows. No target/goal fields on this screen.
- **Header:** `STEP 1 OF 2` badge · Title: *"Who Are You?"* · `Sample Hero` quick-fill button.
- **Inputs:**
  - Hero Name (e.g., `Deniz`)
  - Short Background summary (1 line, e.g., `3 years building C# & .NET APIs`)
  - *(Shown ONLY if LLM enabled)* **AI CV / Portfolio Auto-Fill Box:** Drag-and-drop `.pdf` / `.md` / `.txt` upload OR paste resume text OR portfolio URL + `Extract Skills` button.
  - **Unified Skill Picker:** Search input + Category filter (`language`, `backend`, `database`, `devops`, etc.) + Skill dropdown + Proficiency (`Beginner` / `Intermediate` / `Advanced`) + Years + `+ Add Known` button.
  - **Known Skills Chip Tray:** Displays added skills (`C# · advanced (3y) ×`, `.NET · intermediate (3y) ×`).
- **Primary CTA:** **`Next: Choose Your Targets →`**

---

### View 2: Onboarding Step 2 — "Where Are You Going? (Target Stacks & Confirm)"
**Purpose:** Choose the destination *only*, preview the transition, and confirm before generating the roadmap.
- **Header:** `STEP 2 OF 2` badge · Title: *"Where Are You Going?"*
- **Inputs:**
  - Goal Type selector (`Role` / `Project` / `New Stack`)
  - Goal Title (`e.g. C#/.NET Developer Moving to Kotlin & Cloud`)
  - **Target Stack Picker:** Search + Category filter + Skill dropdown + `+ Add Target` button.
  - **Target Stacks Chip Tray:** Displays selected target skills (`Kotlin ×`, `PostgreSQL ×`, `Docker ×`).
- **Confirmation Preview Card:**
  - Summarizes: `Known: C#, .NET` → `Target: Kotlin, PostgreSQL, Docker`.
- **Actions:** `← Back` and **`Confirm & Forge Quest Map ⚔`** (Roadmap is generated only on confirmation).

---

### View 3: Full-Screen Interactive Quest Map (Primary Screen — NO Right Sidebar!)
**Purpose:** The core gameplay screen. Full-width centered canvas (no cramped sidebars, no stacked vertical text walls).
- **Top Map Toolbar:**
  - Color Legend (`Close >=65%`, `Related 35-64%`, `New <35%`, `Mastered`)
  - Inline `+ Add custom skill` input
  - *(AI only)* `✨ AI Bridges` and `✨ AI Tune` buttons
  - `Excluded (N)` toggle
- **Cross-Stack Ecosystem Bridge Strip** *(shown when relevant missing counterparts exist)*:
  - Example: Moving from `C# / .NET` → `Kotlin` shows glowing bridge cards:
    - `Gradle` *(replaces .NET / MSBuild)* → **`+ Add Quest`**
    - `Ktor / Coroutines` *(replaces ASP.NET Core / Task async)* → **`+ Add Quest`**
- **Duolingo-Style Chapter & Branching Quest Tree:**
  - Each target/prerequisite skill is a **Chapter Banner** (`CHAPTER 1 · Kotlin · 78% match · 1/4 quests`).
  - Inside each Chapter, sub-topics (both static from `skill_metadata.json` and dynamically generated/saved by AI!) render as **3D Circular Quest Orbs** connected by **curved SVG paths**:
    - **Sequential & Parallel Branching DAG:** e.g. `1. Core Types & Null Safety` → branches into two side-by-side parallel orbs (`2. OOP & Sealed Classes` || `3. Coroutines & Async`) → merges into `4. Memory & Production`.
    - **Node States:**
      - `✓` Mastered (green)
      - `▶` Next Recommended (pulsing ring, similarity-colored)
      - `🔒` Locked (prerequisite quest not yet completed)
    - Each orb shows a clean label pill beneath it (`Variables & Types`, `Parallel Processing`, etc.).
  - Clicking **any Quest Orb** opens **View 4 (Quest Mission Card)** directly over the map.

---

### View 4: Quest Mission Card (Centered Popover / Modal on Orb Click)
**Purpose:** Focus on **one single Quest** without cluttering the map.
- **Header:** Chapter & Quest badge (`Kotlin · Q2`) · Category pill · Quest Title (`OOP & Polymorphism`) · Close `✕`.
- **Readiness Pill:** `78% Close Match` + 1-line reason (`Concept overlap with C#`).
- **Unlock Info:** `Unlocks after: Core Types & Null Safety` (or `Entry Quest`).
- **Mission Briefing:**
  - 2–3 sentence explanation
  - Clean dark code snippet block
  - 1 concrete hands-on **Practice Mission**
- **Actions:**
  - Primary CTA: **`Complete Quest (+25 XP) ✓`** (or `Mark Incomplete`)
  - *(AI only)* **`✨ Ask AI Tutor to Generate/Deepen Sub-Tasks`** — generates & saves custom sub-tasks back onto the Quest Map as new tracked Quest Orbs!

---

### View 5: AI Quest Giver / Coach Modal *(AI Only)*
**Purpose:** Context-aware coaching grounded in the hero's saved skills, 0–1 gap scores, and Quest Map progress.
- **Header:** `🤖 Quest Giver & AI Coach`
- **Input:** Question box (`"What should I build this week?"`) + `Ask Coach` button.
- **Output:** Coaching summary + 2–4 tailored mini-project cards (`Skill`, `Why it matters`, `Mini-project`).

---

## 3. Data & Interaction Rules for Designers

1. **LLM-Hidden Clean State:** When no LLM API key is configured, all AI buttons, the Matrix bar, and CV upload **must disappear cleanly**, leaving a 100% complete static Quest Map experience.
2. **Per-User Persistence:** Every hero's data is stored in `data/users/<id>.json` in order: `currentSkills` → `goal` → `learningPath` (including saved AI-generated sub-tasks and completion state).
3. **Never Overwhelm:** Keep map nodes scannable (icon + short title); reveal code snippets and full explanations only inside the focused **Quest Mission Card (View 4)**.
