package com.learningpath.agent

import com.learningpath.model.*
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class DeepSeekMessage(
    val role: String,
    val content: String
)

@Serializable
private data class DeepSeekResponseFormat(
    val type: String = "json_object"
)

@Serializable
private data class DeepSeekChatRequest(
    val model: String,
    val messages: List<DeepSeekMessage>,
    val temperature: Double = 0.4,
    val response_format: DeepSeekResponseFormat = DeepSeekResponseFormat()
)

@Serializable
private data class DeepSeekChoice(
    val message: DeepSeekMessage
)

@Serializable
private data class DeepSeekChatResponse(
    val choices: List<DeepSeekChoice> = emptyList()
)

@Serializable
private data class DeepSeekStructuredPlan(
    val summary: String,
    val advice: List<AgentStepAdvice> = emptyList()
)

@Serializable
private data class DeepSeekExtractedSkill(
    val name: String,
    val level: String = "INTERMEDIATE",
    val yearsExperience: Double = 1.0
)

@Serializable
private data class DeepSeekExtractedDraft(
    val experienceSummary: String = "",
    val skills: List<DeepSeekExtractedSkill> = emptyList()
)

@Serializable
private data class DeepSeekTopicBreakdown(
    val summary: String,
    val subTopics: List<SubTopicLesson> = emptyList()
)

class DeepSeekAgentService(
    private val apiKeyProvider: () -> String? = { System.getenv("DEEPSEEK_API_KEY") },
    private val baseUrlProvider: () -> String = { System.getenv("DEEPSEEK_BASE_URL") ?: "https://api.deepseek.com" },
    private val modelName: String = "deepseek-chat",
    engine: HttpClientEngine = CIO.create()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client = HttpClient(engine) {
        install(ContentNegotiation) {
            json(json)
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 8_000
        }
    }

    suspend fun extractSkillsFromSource(
        request: SkillExtractRequest,
        catalog: List<SkillNode>
    ): ExtractedProfileDraft {
        val fetchedText = request.websiteUrl
            ?.trim()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?.let { url ->
                runCatching {
                    val rawHtml = client.get(url).bodyAsText()
                    rawHtml.replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                        .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                        .replace(Regex("<[^>]+>"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .take(4000)
                }.getOrNull()
            }.orEmpty()

        val combinedText = listOf(request.cvText.trim(), fetchedText)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .take(5000)

        if (combinedText.isBlank()) {
            return ExtractedProfileDraft(
                source = "fallback",
                experienceSummary = "",
                skills = emptyList(),
                fallbackUsed = true,
                fallbackReason = "No CV text or reachable website content provided."
            )
        }

        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return extractFallback(combinedText, catalog, "DEEPSEEK_API_KEY is not configured; used keyword matching.")
        }

        val catalogNames = catalog.joinToString(", ") { it.name }
        val systemPrompt = """
            You extract technical skills from a CV or personal website text.
            Prefer matching skill names from this catalog when applicable: [$catalogNames].
            Respond ONLY with valid JSON:
            {
              "experienceSummary": "1-2 sentence summary of the person's background",
              "skills": [
                { "name": "SkillName", "level": "BEGINNER|INTERMEDIATE|ADVANCED", "yearsExperience": 1.5 }
              ]
            }
        """.trimIndent()

        return try {
            val content = callDeepSeek(apiKey, systemPrompt, combinedText)
            val parsed = json.decodeFromString<DeepSeekExtractedDraft>(cleanJson(content))
            val byNameLower = catalog.associateBy { it.name.lowercase() }
            val mappedSkills = parsed.skills.mapNotNull { s ->
                val name = s.name.trim()
                if (name.isEmpty()) return@mapNotNull null
                val matched = byNameLower[name.lowercase()]
                val level = runCatching { SkillLevel.valueOf(s.level.uppercase()) }.getOrDefault(SkillLevel.INTERMEDIATE)
                UserSkillInput(
                    skillId = matched?.id,
                    name = matched?.name ?: name,
                    level = level,
                    yearsExperience = s.yearsExperience.coerceAtLeast(0.0)
                )
            }.distinctBy { it.skillId?.toString() ?: it.name.lowercase() }

            ExtractedProfileDraft(
                source = "deepseek",
                experienceSummary = parsed.experienceSummary.trim(),
                skills = mappedSkills,
                fallbackUsed = false
            )
        } catch (e: Exception) {
            extractFallback(
                combinedText,
                catalog,
                "DeepSeek extraction failed (${e::class.simpleName}); used deterministic keyword matcher."
            )
        }
    }

    suspend fun explainSkillTopics(
        profile: UserProfile,
        step: LearningStep,
        focusTopic: String?,
        staticCoreTopics: List<SubTopicLesson> = emptyList()
    ): TopicBreakdownResponse {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return topicBreakdownFallback(step, focusTopic, staticCoreTopics, "DEEPSEEK_API_KEY is not configured; using structured topic catalog.")
        }

        val systemPrompt = """
            You are an interactive technical tutor. Break the target skill into 3 to 4 concrete core sub-topics
            (for example, for a language/stack: core syntax/types, OOP/polymorphism, concurrency/parallelism, memory/performance, or real-world patterns)
            and teach each sub-topic clearly with a concise example and a small practice task.
            Respond ONLY with valid JSON:
            {
              "summary": "2 sentence overview tailored to the learner's background",
              "subTopics": [
                {
                  "title": "Sub-topic title",
                  "explanation": "Clear 2-3 sentence explanation",
                  "example": "Short code snippet or concrete architectural example",
                  "practiceTask": "Small hands-on exercise"
                }
              ]
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Learner: ${profile.name}")
            appendLine("Background: ${profile.experienceSummary.ifBlank { "General developer" }}")
            appendLine("Known skills: ${profile.currentSkills.joinToString(", ") { "${it.name} (${it.level})" }.ifBlank { "None" }}")
            appendLine("Target skill to learn & break down: ${step.skillName}")
            appendLine("Prerequisites: ${step.prerequisiteNames.ifEmpty { listOf("None") }.joinToString(", ")}")
            appendLine("Already completed sub-topics: ${step.completedSubTopics.ifEmpty { listOf("None") }.joinToString(", ")}")
            if (staticCoreTopics.isNotEmpty()) {
                appendLine("Canonical core topics for ${step.skillName}: ${staticCoreTopics.joinToString("; ") { it.title }}")
            }
            if (!focusTopic.isNullOrBlank()) {
                appendLine("Learner's specific focus request: $focusTopic")
            }
        }

        return try {
            val content = callDeepSeek(apiKey, systemPrompt, userPrompt)
            val parsed = json.decodeFromString<DeepSeekTopicBreakdown>(cleanJson(content))
            TopicBreakdownResponse(
                source = "deepseek",
                model = modelName,
                skillName = step.skillName,
                summary = parsed.summary,
                subTopics = parsed.subTopics,
                fallbackUsed = false
            )
        } catch (e: Exception) {
            topicBreakdownFallback(
                step,
                focusTopic,
                staticCoreTopics,
                "DeepSeek tutor failed (${e::class.simpleName}); using deterministic topic breakdown."
            )
        }
    }

    suspend fun recommend(
        profile: UserProfile,
        gapAnalysis: GapAnalysisResult,
        pathResponse: LearningPathResponse,
        focusQuestion: String?
    ): AgentPlanResponse {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return buildFallback(
                profile = profile,
                pathResponse = pathResponse,
                focusQuestion = focusQuestion,
                reason = "DEEPSEEK_API_KEY is not configured; using deterministic planner."
            )
        }

        val prompt = buildPrompt(profile, gapAnalysis, pathResponse, focusQuestion)
        val systemPrompt = """
            You are an expert technical learning coach with full access to the learner's pre-saved profile, 0-1 gap similarity scores, and active learning path.
            Respond ONLY with valid JSON matching this schema:
            {
              "summary": "2-3 sentence tailored coaching overview",
              "advice": [
                {
                  "skillName": "Skill name",
                  "whyItMatters": "1 sentence tied to the user's goal",
                  "miniProject": "Concrete hands-on mini-project",
                  "resources": ["Official docs or practice idea"]
                }
              ]
            }
        """.trimIndent()

        return try {
            val content = callDeepSeek(apiKey, systemPrompt, prompt)
            val parsed = json.decodeFromString<DeepSeekStructuredPlan>(cleanJson(content))
            AgentPlanResponse(
                source = "deepseek",
                model = modelName,
                summary = parsed.summary,
                advice = parsed.advice,
                fallbackUsed = false,
                fallbackReason = null
            )
        } catch (e: Exception) {
            buildFallback(
                profile = profile,
                pathResponse = pathResponse,
                focusQuestion = focusQuestion,
                reason = "DeepSeek call failed (${e::class.simpleName}: ${e.message ?: "unknown error"}); using deterministic fallback."
            )
        }
    }

    private suspend fun callDeepSeek(apiKey: String, systemPrompt: String, userPrompt: String): String {
        val endpoint = baseUrlProvider().trimEnd('/') + "/chat/completions"
        val httpResponse = client.post(endpoint) {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(
                DeepSeekChatRequest(
                    model = modelName,
                    messages = listOf(
                        DeepSeekMessage(role = "system", content = systemPrompt),
                        DeepSeekMessage(role = "user", content = userPrompt)
                    )
                )
            )
        }
        if (!httpResponse.status.isSuccess()) {
            val errBody = runCatching { httpResponse.bodyAsText().take(200) }.getOrDefault("")
            error("DeepSeek HTTP ${httpResponse.status.value}${if (errBody.isNotBlank()) ": $errBody" else ""}")
        }
        val chatResponse = httpResponse.body<DeepSeekChatResponse>()
        return chatResponse.choices.firstOrNull()?.message?.content?.trim().orEmpty()
    }

    private fun cleanJson(content: String): String = content
        .removePrefix("```json")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()

    private fun extractFallback(
        text: String,
        catalog: List<SkillNode>,
        reason: String
    ): ExtractedProfileDraft {
        val lower = text.lowercase()
        val matched = catalog.filter { node ->
            val escaped = Regex.escape(node.name.lowercase())
            Regex("(^|[^a-z0-9+])$escaped([^a-z0-9+]|$)").containsMatchIn(lower)
        }.map { node ->
            UserSkillInput(skillId = node.id, name = node.name, level = SkillLevel.INTERMEDIATE, yearsExperience = 1.0)
        }
        return ExtractedProfileDraft(
            source = "fallback",
            experienceSummary = text.lineSequence().firstOrNull { it.isNotBlank() }?.take(180).orEmpty(),
            skills = matched,
            fallbackUsed = true,
            fallbackReason = reason
        )
    }

    private fun topicBreakdownFallback(
        step: LearningStep,
        focusTopic: String?,
        staticCoreTopics: List<SubTopicLesson>,
        reason: String
    ): TopicBreakdownResponse {
        val skill = step.skillName
        val subTopics = staticCoreTopics.ifEmpty {
            listOf(
                SubTopicLesson(
                    title = "$skill Core Concepts & Types",
                    explanation = "Understand the foundational building blocks, syntax, and data model of $skill.",
                    example = "Create a minimal $skill module demonstrating core types and clean function boundaries.",
                    practiceTask = "Write 2 small unit-tested functions using $skill primitives."
                ),
                SubTopicLesson(
                    title = "Abstraction, Polymorphism & Composition",
                    explanation = "Structure $skill code into reusable interfaces, modules, or components without tight coupling.",
                    example = "Define a shared contract and two distinct implementations in $skill.",
                    practiceTask = "Refactor a conditional branch into a polymorphic or composed design."
                ),
                SubTopicLesson(
                    title = "Concurrency, Memory & Performance",
                    explanation = "Learn how $skill handles async/parallel execution, resource lifecycle, and memory/latency trade-offs.",
                    example = "Run two independent tasks concurrently and measure execution time.",
                    practiceTask = "Add timeout/error handling around an asynchronous $skill operation."
                ),
                SubTopicLesson(
                    title = "Production Integration & Testing",
                    explanation = "Connect $skill with real I/O or your target stack and verify edge cases.",
                    example = "Integration test covering both happy path and failure fallback.",
                    practiceTask = "Build a mini-feature in $skill and verify it with automated tests."
                )
            )
        }
        val summary = buildString {
            append("Structured 4-part study breakdown for $skill (offline tutor mode).")
            if (!focusTopic.isNullOrBlank()) {
                append(" Focus requested: $focusTopic.")
            }
        }
        return TopicBreakdownResponse(
            source = "fallback",
            model = "deterministic-tutor",
            skillName = skill,
            summary = summary,
            subTopics = subTopics,
            fallbackUsed = true,
            fallbackReason = reason
        )
    }

    private fun buildPrompt(
        profile: UserProfile,
        gapAnalysis: GapAnalysisResult,
        pathResponse: LearningPathResponse,
        focusQuestion: String?
    ): String {
        val currentSkillsText = if (profile.currentSkills.isEmpty()) {
            "None listed"
        } else {
            profile.currentSkills.joinToString(", ") { "${it.name} (${it.level.name}, ${it.yearsExperience}y)" }
        }
        val gapScoresText = gapAnalysis.missingSkills
            .filter { !it.excluded }
            .take(6)
            .joinToString(", ") { "${it.name}: ${(it.similarityScore * 100).toInt()}% readiness" }
        val remainingSteps = pathResponse.path.steps
            .filter { it.status != StepStatus.DONE && it.status != StepStatus.SKIPPED }
            .take(6)
            .joinToString("\n") { step ->
                "- Step ${step.order}: ${step.skillName} (prereqs: ${step.prerequisiteNames.ifEmpty { listOf("none") }.joinToString(", ")}, status: ${step.status}, completed sub-topics: ${step.completedSubTopics.size})"
            }

        return buildString {
            appendLine("Learner: ${profile.name}")
            if (profile.experienceSummary.isNotBlank()) {
                appendLine("Background: ${profile.experienceSummary}")
            }
            appendLine("Goal (${profile.goal.type}): ${profile.goal.title}")
            appendLine("Current skills: $currentSkillsText")
            appendLine("Gap readiness scores: ${gapScoresText.ifBlank { "All covered" }}")
            appendLine("Progress: ${pathResponse.progress.completionPercent}% complete")
            appendLine("Upcoming steps:")
            appendLine(remainingSteps.ifBlank { "- All steps completed!" })
            if (!focusQuestion.isNullOrBlank()) {
                appendLine("Learner's question: $focusQuestion")
            }
            appendLine("Provide concise, practical advice and a mini-project for up to 4 upcoming steps.")
        }
    }

    private fun buildFallback(
        profile: UserProfile,
        pathResponse: LearningPathResponse,
        focusQuestion: String?,
        reason: String
    ): AgentPlanResponse {
        val upcoming = pathResponse.path.steps
            .filter { it.status != StepStatus.DONE && it.status != StepStatus.SKIPPED }
            .take(4)

        val advice = upcoming.map { step ->
            val prereqText = if (step.prerequisiteNames.isNotEmpty()) {
                "Builds directly on ${step.prerequisiteNames.joinToString(" -> ")}."
            } else {
                "Core foundation for '${profile.goal.title}'."
            }
            AgentStepAdvice(
                skillName = step.skillName,
                whyItMatters = "$prereqText Essential for reaching your ${profile.goal.type.name.lowercase()} goal.",
                miniProject = "Build a small, testable ${step.skillName} module (~${step.estimatedHours}h) and integrate it with your existing stack.",
                resources = listOf(
                    "Official ${step.skillName} documentation & quickstart",
                    "Hands-on sandbox exercise focusing on ${step.skillName} fundamentals"
                )
            )
        }

        val summary = buildString {
            append("Offline coaching plan for ${profile.name} targeting '${profile.goal.title}' ")
            append("(${pathResponse.progress.completionPercent}% complete). ")
            if (upcoming.isNotEmpty()) {
                append("Focus next on ${upcoming.first().skillName} before advancing through ${upcoming.size} queued step(s).")
            } else {
                append("All active steps are completed—consider adding a stretch skill or new goal.")
            }
            if (!focusQuestion.isNullOrBlank()) {
                append(" Regarding your question (\"$focusQuestion\"): prioritize the earliest unblocked step in the dependency order.")
            }
        }

        return AgentPlanResponse(
            source = "fallback",
            model = "deterministic-planner",
            summary = summary,
            advice = advice,
            fallbackUsed = true,
            fallbackReason = reason
        )
    }
}
