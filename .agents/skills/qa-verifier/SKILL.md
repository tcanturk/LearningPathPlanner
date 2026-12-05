---
name: qa-verifier
description: >-
  Pre-review verification checklist for LearningPathPlanner: automated tests,
  worklog line limits, secret hygiene, and explicit commit-approval gating.
---

# QA Verifier Skill

## Checklist
1. **Run Tests:** `JAVA_HOME=/Library/Java/JavaVirtualMachines/microsoft-11.jdk/Contents/Home ./gradlew test --no-daemon` — all tests must pass.
2. **Worklog Check:** Confirm `.worklog/README.md` is under 200 lines, has no personal details, and records the active day's decision (`D2` for Day 2).
3. **Secret Scan:** Confirm no API keys, `.env` files, or `data/` files are tracked by git.
4. **Commit Gate:** Never run `git commit` without user approval; always present the proposed commit message and `.worklog/README.md` entry first.
