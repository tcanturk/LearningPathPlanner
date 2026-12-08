package com.learningpath.agent

import com.learningpath.model.*
import io.ktor.client.*
import io.ktor.client.engine.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper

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

@Serializable
private data class LlmGapInsightsPayload(
    val summary: String,
    val suggestedSkills: List<String> = emptyList()
)

@Serializable
private data class LlmRoadmapPayload(
    val summary: String,
    val refinements: List<RoadmapRefinementItem> = emptyList()
)

class DeepSeekAgentService(
    private val llmProvider: LlmProvider = OpenAiCompatibleLlmProvider(),
    urlFetchEngine: HttpClientEngine = CIO.create()
) {
    // Secondary constructor kept for MockEngine-based tests
    constructor(
        apiKeyProvider: () -> String? = { System.getenv("DEEPSEEK_API_KEY") },
        baseUrlProvider: () -> String = { System.getenv("DEEPSEEK_BASE_URL") ?: "https://api.deepseek.com" },
        modelName: String = "deepseek-chat",
        engine: HttpClientEngine = CIO.create()
    ) : this(
        llmProvider = OpenAiCompatibleLlmProvider(
            providerName = "deepseek",
            modelName = modelName,
            apiKeyProvider = apiKeyProvider,
            baseUrlProvider = baseUrlProvider,
            engine = engine
        ),
        urlFetchEngine = engine
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val fetchClient = HttpClient(urlFetchEngine) {
        install(HttpTimeout) {
            requestTimeoutMillis = 12_000
            connectTimeoutMillis = 6_000
        }
    }

    fun status(): AgentStatusResponse = AgentStatusResponse(
        enabled = llmProvider.isConfigured(),
        provider = llmProvider.providerName,
        model = llmProvider.modelName
    )

    fun extractTextFromPdf(pdfBytes: ByteArray): String =
        PDDocument.load(pdfBytes).use { doc ->
            PDFTextStripper().getText(doc).trim()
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
                    val rawHtml = fetchClient.get(url).bodyAsText()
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

        if (!llmProvider.isConfigured()) {
            return extractFallback(combinedText, catalog, "${llmProvider.providerName} API key is not configured; used keyword matching.")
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
            val content = llmProvider.completeJson(systemPrompt, combinedText)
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
                source = llmProvider.providerName,
                experienceSummary = parsed.experienceSummary.trim(),
                skills = mappedSkills,
                fallbackUsed = false
            )
        } catch (e: Exception) {
            extractFallback(
                combinedText,
                catalog,
                "${llmProvider.providerName} extraction failed (${e::class.simpleName}); used deterministic keyword matcher."
            )
        }
    }

    suspend fun analyzeGapInsights(
        profile: UserProfile,
        gapAnalysis: GapAnalysisResult
    ): GapInsightsResponse {
        val activeGaps = gapAnalysis.missingSkills.filter { !it.excluded }
        if (!llmProvider.isConfigured()) {
            return gapInsightsFallback(profile, gapAnalysis, activeGaps, "${llmProvider.providerName} API key is not configured.")
        }

        val systemPrompt = """
            You are a technical career & skill-gap analyst.
            Compare the learner's known stack against their target roadmap.
            In addition to summarizing the 0-1 similarity scores, recommend up to 3 missing ecosystem equivalents or bridge tools NOT already in the roadmap
            (for example: if moving from C#/.NET to Kotlin, suggest Gradle or Ktor/Coroutines instead of .NET tools; if moving from Python to Node, suggest TypeScript/npm tooling).
            Respond ONLY with valid JSON:
            {
              "summary": "2 sentence gap & ecosystem transition insight",
              "suggestedSkills": ["BridgeSkill1", "BridgeSkill2"]
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Learner: ${profile.name} (${profile.experienceSummary.ifBlank { "No summary" }})")
            appendLine("Goal (${profile.goal.type}): ${profile.goal.title}")
            appendLine("Known: ${gapAnalysis.knownSkills.joinToString(", ").ifBlank { "None" }}")
            appendLine("Missing with 0-1 similarity: ${activeGaps.joinToString(", ") { "${it.name} (${it.similarityScore})" }}")
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmGapInsightsPayload>(cleanJson(content))
            GapInsightsResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                summary = parsed.summary,
                suggestedSkills = parsed.suggestedSkills.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4),
                fallbackUsed = false
            )
        } catch (e: Exception) {
            gapInsightsFallback(profile, gapAnalysis, activeGaps, "${llmProvider.providerName} gap analysis failed (${e::class.simpleName}).")
        }
    }

    suspend fun refineRoadmap(
        profile: UserProfile,
        pathResponse: LearningPathResponse
    ): Pair<RoadmapRefineResponse, List<RoadmapRefinementItem>> {
        if (!llmProvider.isConfigured()) {
            val resp = RoadmapRefineResponse(
                source = "fallback",
                model = "deterministic-roadmap",
                summary = "Using static topological Quest Map ordering (${pathResponse.path.steps.size} units).",
                updatedPath = pathResponse,
                fallbackUsed = true,
                fallbackReason = "${llmProvider.providerName} API key is not configured."
            )
            return resp to emptyList()
        }

        val systemPrompt = """
            You are a curriculum architect. Given a topological learning path, refine estimatedHours (1-40)
            and write a concise 1-sentence milestoneNote tailored to the learner's background and similarity score.
            Do NOT invent or remove skills. Respond ONLY with valid JSON:
            {
              "summary": "1-2 sentence rationale for the refined roadmap",
              "refinements": [
                { "skillName": "ExactSkillName", "estimatedHours": 8, "milestoneNote": "Tailored milestone note" }
              ]
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Learner: ${profile.name}, Background: ${profile.experienceSummary.ifBlank { "General" }}")
            appendLine("Goal: ${profile.goal.title}")
            pathResponse.path.steps.forEach { step ->
                appendLine("- ${step.skillName} (similarity=${step.similarityScore}, hours=${step.estimatedHours}, prereqs=${step.prerequisiteNames})")
            }
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmRoadmapPayload>(cleanJson(content))
            val resp = RoadmapRefineResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                summary = parsed.summary,
                updatedPath = pathResponse,
                fallbackUsed = false
            )
            resp to parsed.refinements
        } catch (e: Exception) {
            val resp = RoadmapRefineResponse(
                source = "fallback",
                model = "deterministic-roadmap",
                summary = "Using static topological Quest Map ordering (${pathResponse.path.steps.size} units).",
                updatedPath = pathResponse,
                fallbackUsed = true,
                fallbackReason = "${llmProvider.providerName} roadmap refinement failed (${e::class.simpleName})."
            )
            resp to emptyList()
        }
    }

    suspend fun explainSkillTopics(
        profile: UserProfile,
        step: LearningStep,
        focusTopic: String?,
        staticCoreTopics: List<SubTopicLesson> = emptyList()
    ): TopicBreakdownResponse {
        if (!llmProvider.isConfigured()) {
            return topicBreakdownFallback(step, focusTopic, staticCoreTopics, "${llmProvider.providerName} API key is not configured; using structured topic catalog.")
        }

        val systemPrompt = """
            You are an interactive technical tutor. Break the target skill into 3 to 4 concrete core sub-topics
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
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<DeepSeekTopicBreakdown>(cleanJson(content))
            TopicBreakdownResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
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
                "${llmProvider.providerName} tutor failed (${e::class.simpleName}); using deterministic topic breakdown."
            )
        }
    }

    suspend fun recommend(
        profile: UserProfile,
        gapAnalysis: GapAnalysisResult,
        pathResponse: LearningPathResponse,
        focusQuestion: String?
    ): AgentPlanResponse {
        if (!llmProvider.isConfigured()) {
            return buildFallback(
                profile = profile,
                pathResponse = pathResponse,
                focusQuestion = focusQuestion,
                reason = "${llmProvider.providerName} API key is not configured; using deterministic planner."
            )
        }

        val prompt = buildPrompt(profile, gapAnalysis, pathResponse, focusQuestion)
        val systemPrompt = """
            You are an expert technical learning coach / Quest Giver with full access to the learner's pre-saved profile, 0-1 gap similarity scores, and active Quest Map.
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
            val content = llmProvider.completeJson(systemPrompt, prompt)
            val parsed = json.decodeFromString<DeepSeekStructuredPlan>(cleanJson(content))
            AgentPlanResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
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
                reason = "${llmProvider.providerName} call failed (${e::class.simpleName}: ${e.message ?: "unknown error"}); using deterministic fallback."
            )
        }
    }

    private fun cleanJson(content: String): String = content
        .removePrefix("```json")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()

    private fun gapInsightsFallback(
        profile: UserProfile,
        gapAnalysis: GapAnalysisResult,
        activeGaps: List<GapSkill>,
        reason: String
    ): GapInsightsResponse {
        val highMatch = activeGaps.filter { it.similarityScore >= 0.65 }.map { it.name }
        val newTerritory = activeGaps.filter { it.similarityScore < 0.35 }.map { it.name }
        val bridgeNames = gapAnalysis.bridgeRecommendations.map { it.skillName }
        val summary = buildString {
            append("Deterministic gap analysis for '${profile.goal.title}': ${activeGaps.size} missing skill(s). ")
            if (highMatch.isNotEmpty()) append("Fastest wins (≥65% match): ${highMatch.joinToString(", ")}. ")
            if (newTerritory.isNotEmpty()) append("New territory requiring fundamentals: ${newTerritory.joinToString(", ")}. ")
            if (bridgeNames.isNotEmpty()) append("Recommended ecosystem bridges: ${bridgeNames.joinToString(", ")}.")
        }
        return GapInsightsResponse(
            source = "fallback",
            model = "deterministic-gap-analyzer",
            summary = summary.trim(),
            suggestedSkills = bridgeNames,
            fallbackUsed = true,
            fallbackReason = reason
        )
    }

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
                )
            )
        }
        val summary = buildString {
            append("Structured study breakdown for $skill (offline tutor mode).")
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
