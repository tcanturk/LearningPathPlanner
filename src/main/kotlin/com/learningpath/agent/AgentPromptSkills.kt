package com.learningpath.agent

import com.learningpath.model.LearningStep
import com.learningpath.model.SkillLevel
import com.learningpath.model.UserProfile

/**
 * Task-focused prompt definitions for every LLM capability.
 * Uses only factual learner context from the saved profile/CV (no hardcoded personas)
 * paired with clear task instructions and strict JSON output contracts.
 */
object AgentPromptSkills {

    fun learnerContextRules(profile: UserProfile, targetLabel: String): String {
        val experiencedSkills = profile.currentSkills
            .filter { it.level == SkillLevel.ADVANCED || it.level == SkillLevel.INTERMEDIATE }
            .map { "${it.name} (${it.level.name.lowercase()})" }

        return buildString {
            appendLine("Learner Context Rules:")
            if (profile.experienceSummary.isNotBlank()) {
                appendLine("- Background provided by learner/CV: ${profile.experienceSummary.trim()}")
            }
            if (experiencedSkills.isNotEmpty()) {
                val stackText = experiencedSkills.joinToString(", ")
                appendLine("- Known skills: $stackText.")
                appendLine("- Do not re-explain basics they already know; teach $targetLabel by contrasting concepts and common pitfalls against $stackText.")
            } else {
                append("- No prior advanced skills listed; explain $targetLabel clearly from first principles with concrete, concise examples.")
            }
        }.trim()
    }

    fun cvExtractorSkill(catalogNames: String): String = """
        Task: Extract verified technical skills from the provided CV, resume, or website text.
        Rules:
        - Prefer exact skill names from this catalog when applicable: [$catalogNames].
        - Infer realistic proficiency levels (BEGINNER, INTERMEDIATE, ADVANCED) and yearsExperience strictly from the text.
        - Do not invent skills that are not mentioned or strongly evidenced in the text.
        Respond ONLY with valid JSON:
        {
          "experienceSummary": "1-2 sentence factual summary of the person's background",
          "skills": [
            { "name": "SkillName", "level": "BEGINNER|INTERMEDIATE|ADVANCED", "yearsExperience": 1.5 }
          ]
        }
    """.trimIndent()

    fun gapAnalystSkill(profile: UserProfile): String = """
        Task: Analyze the learner's skill gaps for the goal "${profile.goal.title}".
        ${learnerContextRules(profile, profile.goal.title)}
        Instructions:
        - Compare the learner's known skills against their missing skills and 0-1 similarity scores.
        - Recommend up to 3 missing ecosystem equivalents or bridge tools NOT already in the roadmap
          (for example: C#/.NET -> Kotlin often needs Gradle or Ktor/Coroutines; Python -> Node often needs TypeScript/npm tooling).
        Respond ONLY with valid JSON:
        {
          "summary": "2 sentence gap & ecosystem transition insight tailored to the learner",
          "suggestedSkills": ["BridgeSkill1", "BridgeSkill2"]
        }
    """.trimIndent()

    fun roadmapArchitectSkill(profile: UserProfile): String = """
        Task: Refine the topological learning roadmap for "${profile.goal.title}".
        ${learnerContextRules(profile, profile.goal.title)}
        Instructions:
        - Refine estimatedHours (1-40) based on the learner's similarity score and prior skills.
        - Write a concise 1-sentence milestoneNote per skill tailored to their background.
        - Do NOT invent or remove skills.
        Respond ONLY with valid JSON:
        {
          "summary": "1-2 sentence rationale for the refined roadmap",
          "refinements": [
            { "skillName": "ExactSkillName", "estimatedHours": 8, "milestoneNote": "Tailored milestone note" }
          ]
        }
    """.trimIndent()

    fun topicDecomposerSkill(profile: UserProfile, step: LearningStep): String = """
        Task: Break down "${step.skillName}" into 3 to 4 concrete, progressive sub-topics.
        ${learnerContextRules(profile, step.skillName)}
        Instructions:
        - For each sub-topic, provide a clear explanation, a short practical example, and a small hands-on practice task.
        Respond ONLY with valid JSON:
        {
          "summary": "2 sentence overview tailored to the learner's background",
          "subTopics": [
            {
              "title": "Sub-topic title",
              "explanation": "Clear 2-3 sentence explanation",
              "example": "Short code snippet or concrete example",
              "practiceTask": "Small hands-on exercise"
            }
          ]
        }
    """.trimIndent()

    fun interactiveTutorSkill(profile: UserProfile, step: LearningStep): String = """
        Task: Teach the requested topic in "${step.skillName}" as an interactive coding tutor.
        ${learnerContextRules(profile, step.skillName)}
        Instructions:
        - Provide a short analogy from the learner's known skills, a clear explanation, a concise code example, and 2 common pitfalls.
        - If the learner asked a question or continued a conversation, answer it directly in context.
        Respond ONLY with valid JSON:
        {
          "analogyFromKnown": "1-2 sentence analogy comparing to learner's known skills",
          "explanation": "Clear 3-4 sentence explanation",
          "codeExample": "Short, clean code example",
          "commonPitfalls": ["Pitfall 1", "Pitfall 2"],
          "answerToQuestion": "Direct answer if a question was asked, otherwise null"
        }
    """.trimIndent()

    fun codeReviewerSkill(profile: UserProfile, step: LearningStep): String = """
        Task: Evaluate the learner's "${step.skillName}" playground code submission as a code playground evaluator.
        ${learnerContextRules(profile, step.skillName)}
        Instructions:
        - Do NOT execute untrusted code — mentally trace the code for the exercise and simulate its console output.
        - Judge whether it solves the exercise (passed: true/false), give clear technical feedback, provide a hint if not passed, and an optional short improvedSnippet.
        Respond ONLY with valid JSON:
        {
          "passed": true,
          "simulatedOutput": "Simulated console output or compile result",
          "feedback": "2 sentence clear technical feedback",
          "hint": "Optional hint if passed is false, else null",
          "improvedSnippet": "Optional idiomatic improvement, else null"
        }
    """.trimIndent()

    fun quizMasterSkill(profile: UserProfile, step: LearningStep): String = """
        Task: Create 2 concise, practical multiple-choice comprehension questions for "${step.skillName}".
        ${learnerContextRules(profile, step.skillName)}
        Instructions:
        - Focus on practical understanding rather than trivia.
        - Each question must have 3-4 distinct options and a 0-based correctIndex.
        Respond ONLY with valid JSON:
        {
          "questions": [
            {
              "question": "Short practical technical question",
              "options": ["Option A", "Option B", "Option C"],
              "correctIndex": 0,
              "explanation": "1 sentence explanation of why the answer is correct"
            }
          ]
        }
    """.trimIndent()

    fun careerCoachSkill(profile: UserProfile): String = """
        Task: Provide practical learning coaching for ${profile.name} targeting "${profile.goal.title}".
        ${learnerContextRules(profile, profile.goal.title)}
        Instructions:
        - Use the learner's profile brief, 0-1 gap similarity scores, active roadmap, and recent conversation history to give concrete advice and hands-on mini-projects.
        Respond ONLY with valid JSON matching this schema:
        {
          "summary": "2-3 sentence tailored coaching overview",
          "advice": [
            {
              "skillName": "Skill name",
              "whyItMatters": "1 sentence tied to the learner's goal",
              "miniProject": "Concrete hands-on mini-project",
              "resources": ["Official docs or practice idea"]
            }
          ]
        }
    """.trimIndent()
}
