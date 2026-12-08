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

@Serializable
private data class LlmTeachPayload(
    val analogyFromKnown: String = "",
    val explanation: String,
    val codeExample: String = "",
    val commonPitfalls: List<String> = emptyList(),
    val answerToQuestion: String? = null
)

@Serializable
private data class LlmPlaygroundPayload(
    val passed: Boolean = false,
    val simulatedOutput: String = "",
    val feedback: String,
    val hint: String? = null,
    val improvedSnippet: String? = null
)

@Serializable
private data class LlmQuizPayload(
    val questions: List<QuizQuestion> = emptyList()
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
                if (name.isEmpty() || name.length > 60) return@mapNotNull null
                val matched = byNameLower[name.lowercase()]
                val level = runCatching { SkillLevel.valueOf(s.level.uppercase()) }.getOrDefault(SkillLevel.INTERMEDIATE)
                UserSkillInput(
                    skillId = matched?.id,
                    name = matched?.name ?: name,
                    level = level,
                    yearsExperience = s.yearsExperience.coerceIn(0.0, 50.0)
                )
            }.distinctBy { it.skillId?.toString() ?: it.name.lowercase() }

            val summary = parsed.experienceSummary.trim()
            if (summary.isBlank() && mappedSkills.isEmpty()) {
                error("LLM returned empty skill extraction payload")
            }

            ExtractedProfileDraft(
                source = llmProvider.providerName,
                experienceSummary = summary,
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
            appendLine(buildProfileBrief(profile, gapAnalysis = gapAnalysis))
            appendLine("Missing with 0-1 similarity: ${activeGaps.joinToString(", ") { "${it.name} (${it.similarityScore})" }}")
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmGapInsightsPayload>(cleanJson(content))
            val summary = parsed.summary.trim()
            if (summary.isBlank()) error("LLM returned empty gap insight summary")
            GapInsightsResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                summary = summary,
                suggestedSkills = parsed.suggestedSkills
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it.length <= 50 }
                    .distinct()
                    .take(4),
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
            appendLine(buildProfileBrief(profile, pathResponse = pathResponse))
            appendLine("Current roadmap steps:")
            pathResponse.path.steps.forEach { step ->
                appendLine("- ${step.skillName} (similarity=${step.similarityScore}, hours=${step.estimatedHours}, prereqs=${step.prerequisiteNames})")
            }
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmRoadmapPayload>(cleanJson(content))
            val summary = parsed.summary.trim()
            if (summary.isBlank()) error("LLM returned empty roadmap refinement summary")
            val sanitizedRefinements = parsed.refinements.mapNotNull { item ->
                val name = item.skillName.trim()
                if (name.isEmpty()) return@mapNotNull null
                item.copy(
                    skillName = name,
                    estimatedHours = item.estimatedHours?.coerceIn(1, 40),
                    milestoneNote = item.milestoneNote?.trim()?.take(240)?.takeIf { it.isNotEmpty() }
                )
            }
            val resp = RoadmapRefineResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                summary = summary,
                updatedPath = pathResponse,
                fallbackUsed = false
            )
            resp to sanitizedRefinements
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
        staticCoreTopics: List<SubTopicLesson> = emptyList(),
        pathResponse: LearningPathResponse? = null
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
            appendLine(buildProfileBrief(profile, pathResponse = pathResponse))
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
            val validTopics = parsed.subTopics
                .map {
                    it.copy(
                        title = it.title.trim(),
                        explanation = it.explanation.trim(),
                        example = it.example.trim(),
                        practiceTask = it.practiceTask.trim()
                    )
                }
                .filter { it.title.isNotEmpty() && it.explanation.isNotEmpty() }
                .take(6)
            val summary = parsed.summary.trim()
            if (summary.isBlank() || validTopics.isEmpty()) {
                error("LLM returned empty topic breakdown")
            }
            TopicBreakdownResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                skillName = step.skillName,
                summary = summary,
                subTopics = validTopics,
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
        focusQuestion: String?,
        history: List<ChatTurn> = emptyList()
    ): AgentPlanResponse {
        if (!llmProvider.isConfigured()) {
            return buildFallback(
                profile = profile,
                pathResponse = pathResponse,
                focusQuestion = focusQuestion,
                reason = "${llmProvider.providerName} API key is not configured; using deterministic planner."
            )
        }

        val prompt = buildPrompt(profile, gapAnalysis, pathResponse, focusQuestion, history)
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
            val summary = parsed.summary.trim()
            val validAdvice = parsed.advice
                .map {
                    it.copy(
                        skillName = it.skillName.trim(),
                        whyItMatters = it.whyItMatters.trim(),
                        miniProject = it.miniProject.trim(),
                        resources = it.resources.map { r -> r.trim() }.filter { r -> r.isNotEmpty() }
                    )
                }
                .filter { it.skillName.isNotEmpty() && it.whyItMatters.isNotEmpty() }
                .take(6)
            if (summary.isBlank()) error("LLM returned empty coach summary")
            AgentPlanResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                summary = summary,
                advice = validAdvice,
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

    suspend fun teachTopic(
        profile: UserProfile,
        step: LearningStep,
        request: TeachTopicRequest,
        pathResponse: LearningPathResponse? = null
    ): TeachTopicResponse {
        val knownSummary = profile.currentSkills.joinToString(", ") { "${it.name} (${it.level.name.lowercase()})" }
            .ifBlank { "general programming" }
        if (!llmProvider.isConfigured()) {
            return teachFallback(step, request, knownSummary, "${llmProvider.providerName} API key not configured.")
        }

        val systemPrompt = """
            You are an interactive coding tutor like Swift Playgrounds.
            Teach the requested topic using a clear analogy from the learner's known skills, a concise explanation,
            a short runnable code example, and 2 common pitfalls. If the learner asked a question or continued a chat, answer it directly in context.
            Respond ONLY with valid JSON:
            {
              "analogyFromKnown": "1-2 sentence analogy comparing to learner's known stack",
              "explanation": "Clear 3-4 sentence explanation",
              "codeExample": "Short, clean code example",
              "commonPitfalls": ["Pitfall 1", "Pitfall 2"],
              "answerToQuestion": "Direct answer if a question was asked, otherwise null"
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine(buildProfileBrief(profile, pathResponse = pathResponse))
            appendLine("Target skill: ${step.skillName} (similarity=${step.similarityScore})")
            appendLine("Topic to teach: ${request.topicTitle}")
            val chatCtx = formatChatHistory(request.history)
            if (chatCtx.isNotBlank()) {
                appendLine(chatCtx)
            }
            if (!request.question.isNullOrBlank()) {
                appendLine("Learner's latest question: ${request.question.trim()}")
            }
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmTeachPayload>(cleanJson(content))
            val explanation = parsed.explanation.trim()
            if (explanation.isBlank()) error("LLM returned empty lesson explanation")
            TeachTopicResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                analogyFromKnown = parsed.analogyFromKnown.trim().ifBlank {
                    "Relate ${request.topicTitle} in ${step.skillName} to patterns you know from $knownSummary."
                },
                explanation = explanation,
                codeExample = parsed.codeExample.trim(),
                commonPitfalls = parsed.commonPitfalls.map { it.trim() }.filter { it.isNotEmpty() }.take(4),
                answerToQuestion = parsed.answerToQuestion?.trim()?.takeIf { it.isNotEmpty() },
                fallbackUsed = false
            )
        } catch (e: Exception) {
            teachFallback(step, request, knownSummary, "${llmProvider.providerName} teach call failed (${e::class.simpleName}).")
        }
    }

    suspend fun evaluatePlayground(
        profile: UserProfile,
        step: LearningStep,
        request: PlaygroundEvaluateRequest,
        pathResponse: LearningPathResponse? = null
    ): PlaygroundEvaluateResponse {
        val code = request.userCode.trim()
        if (code.length < 8) {
            return PlaygroundEvaluateResponse(
                source = "validator",
                model = "rubric-check",
                passed = false,
                simulatedOutput = "// No executable code submitted yet.",
                feedback = "Write a few lines of ${step.skillName} code solving the exercise, then click Run & Evaluate.",
                hint = "Start from the starter code and complete the required logic.",
                fallbackUsed = true
            )
        }

        if (!llmProvider.isConfigured()) {
            return playgroundFallback(step, request, "${llmProvider.providerName} API key not configured.")
        }

        val systemPrompt = """
            You are an interactive code playground evaluator (like Swift Playgrounds live feedback).
            Do NOT execute untrusted code — mentally trace the learner's code for the given exercise, simulate its console output,
            judge whether it solves the exercise (passed: true/false), give encouraging mentor feedback tailored to their background, a hint if not passed,
            and an optional short improvedSnippet.
            Respond ONLY with valid JSON:
            {
              "passed": true,
              "simulatedOutput": "Simulated console output or compile result",
              "feedback": "2 sentence encouraging technical feedback",
              "hint": "Optional hint if passed is false, else null",
              "improvedSnippet": "Optional idiomatic improvement, else null"
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine(buildProfileBrief(profile, pathResponse = pathResponse))
            appendLine("Target skill: ${step.skillName} | Topic: ${request.topicTitle}")
            appendLine("Exercise: ${request.exercisePrompt}")
            appendLine("Learner's code:")
            appendLine(code.take(3000))
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmPlaygroundPayload>(cleanJson(content))
            val feedback = parsed.feedback.trim()
            if (feedback.isBlank()) error("LLM returned empty playground feedback")
            PlaygroundEvaluateResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                passed = parsed.passed,
                simulatedOutput = parsed.simulatedOutput.trim().ifBlank { "(no console output)" },
                feedback = feedback,
                hint = parsed.hint?.trim()?.takeIf { it.isNotEmpty() },
                improvedSnippet = parsed.improvedSnippet?.trim()?.takeIf { it.isNotEmpty() },
                fallbackUsed = false
            )
        } catch (e: Exception) {
            playgroundFallback(step, request, "${llmProvider.providerName} playground evaluator failed (${e::class.simpleName}).")
        }
    }

    suspend fun generateQuiz(
        profile: UserProfile,
        step: LearningStep,
        topicTitle: String,
        pathResponse: LearningPathResponse? = null
    ): TopicQuizResponse {
        if (!llmProvider.isConfigured()) {
            return quizFallback(step, topicTitle, "${llmProvider.providerName} API key not configured.")
        }

        val systemPrompt = """
            Create 2 concise multiple-choice comprehension questions to verify the learner mastered the topic.
            Each question must have 3-4 options and a 0-based correctIndex.
            Respond ONLY with valid JSON:
            {
              "questions": [
                {
                  "question": "Short technical question",
                  "options": ["Option A", "Option B", "Option C"],
                  "correctIndex": 0,
                  "explanation": "1 sentence explanation of why the answer is correct"
                }
              ]
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine(buildProfileBrief(profile, pathResponse = pathResponse))
            appendLine("Target skill: ${step.skillName}")
            appendLine("Topic for quick quiz: $topicTitle")
        }

        return try {
            val content = llmProvider.completeJson(systemPrompt, userPrompt)
            val parsed = json.decodeFromString<LlmQuizPayload>(cleanJson(content))
            val valid = parsed.questions
                .map { q ->
                    q.copy(
                        question = q.question.trim(),
                        options = q.options.map { it.trim() }.filter { it.isNotEmpty() },
                        explanation = q.explanation.trim().ifBlank { "Review the lesson example for details." }
                    )
                }
                .filter { it.question.isNotEmpty() && it.options.size in 2..5 && it.correctIndex in it.options.indices }
            if (valid.isEmpty()) error("No valid quiz questions returned")
            TopicQuizResponse(
                source = llmProvider.providerName,
                model = llmProvider.modelName,
                questions = valid.take(3),
                fallbackUsed = false
            )
        } catch (e: Exception) {
            quizFallback(step, topicTitle, "${llmProvider.providerName} quiz generation failed (${e::class.simpleName}).")
        }
    }

    private fun teachFallback(
        step: LearningStep,
        request: TeachTopicRequest,
        knownSummary: String,
        reason: String
    ): TeachTopicResponse {
        val matchingTopic = step.coreTopics.firstOrNull { it.title.equals(request.topicTitle, ignoreCase = true) }
        return TeachTopicResponse(
            source = "fallback",
            model = "offline-tutor",
            analogyFromKnown = "Connect ${request.topicTitle} in ${step.skillName} back to patterns you already know from $knownSummary.",
            explanation = matchingTopic?.explanation ?: "Focus on core syntax, data flow, and testing for ${request.topicTitle} in ${step.skillName}.",
            codeExample = matchingTopic?.example ?: "// Starter example for ${request.topicTitle}",
            commonPitfalls = listOf(
                "Skipping edge-case and null/error handling in ${step.skillName}.",
                "Writing monolithic logic instead of small testable functions."
            ),
            answerToQuestion = request.question?.takeIf { it.isNotBlank() }?.let {
                "Offline tutor note for \"$it\": review the example above and test one small variation in the Playground tab."
            },
            fallbackUsed = true,
            fallbackReason = reason
        )
    }

    private fun playgroundFallback(
        step: LearningStep,
        request: PlaygroundEvaluateRequest,
        reason: String
    ): PlaygroundEvaluateResponse {
        val lines = request.userCode.trim().lines().filter { it.isNotBlank() }
        val looksSubstantial = lines.size >= 2 && request.userCode.trim().length >= 25
        return PlaygroundEvaluateResponse(
            source = "fallback",
            model = "offline-rubric",
            passed = looksSubstantial,
            simulatedOutput = if (looksSubstantial) "[Offline Check] Syntax structure looks reasonable (${lines.size} lines)." else "[Offline Check] Code looks incomplete.",
            feedback = if (looksSubstantial) {
                "Nice attempt on ${request.topicTitle}! Run it locally in your ${step.skillName} toolchain to verify runtime output."
            } else {
                "Add a bit more implementation to address: ${request.exercisePrompt}"
            },
            hint = if (looksSubstantial) null else "Include a function or type definition matching the exercise.",
            fallbackUsed = true,
            fallbackReason = reason
        )
    }

    private fun quizFallback(
        step: LearningStep,
        topicTitle: String,
        reason: String
    ): TopicQuizResponse = TopicQuizResponse(
        source = "fallback",
        model = "offline-quiz",
        questions = listOf(
            QuizQuestion(
                question = "What is the best way to validate your understanding of $topicTitle in ${step.skillName}?",
                options = listOf(
                    "Build a small, testable example covering happy and edge cases",
                    "Memorize syntax without writing code",
                    "Skip prerequisites and deploy directly"
                ),
                correctIndex = 0,
                explanation = "Hands-on, tested mini-exercises cement concepts far better than passive reading."
            ),
            QuizQuestion(
                question = "When transitioning to ${step.skillName} from another stack, what should you check first?",
                options = listOf(
                    "Copy-paste syntax from your old language unchanged",
                    "Map idioms, types, and error-handling patterns to ${step.skillName} conventions",
                    "Avoid reading official documentation"
                ),
                correctIndex = 1,
                explanation = "Mapping familiar concepts to idiomatic ${step.skillName} patterns avoids subtle bugs."
            )
        ),
        fallbackUsed = true,
        fallbackReason = reason
    )

    internal fun buildProfileBrief(
        profile: UserProfile,
        gapAnalysis: GapAnalysisResult? = null,
        pathResponse: LearningPathResponse? = null
    ): String {
        val knownSkills = if (profile.currentSkills.isEmpty()) {
            "None listed"
        } else {
            profile.currentSkills.joinToString(", ") { "${it.name} (${it.level.name.lowercase()}, ${it.yearsExperience}y)" }
        }
        return buildString {
            appendLine("=== LEARNER PROFILE BRIEF ===")
            appendLine("Learner: ${profile.name}")
            if (profile.experienceSummary.isNotBlank()) {
                appendLine("Background: ${profile.experienceSummary.trim()}")
            }
            appendLine("Known skills: $knownSkills")
            appendLine("Goal (${profile.goal.type}): ${profile.goal.title}")
            if (gapAnalysis != null) {
                val activeGaps = gapAnalysis.missingSkills.filter { !it.excluded }.take(6)
                if (activeGaps.isNotEmpty()) {
                    appendLine("Gap readiness: ${activeGaps.joinToString(", ") { "${it.name} ${(it.similarityScore * 100).toInt()}%" }}")
                }
                if (gapAnalysis.bridgeRecommendations.isNotEmpty()) {
                    appendLine("Ecosystem bridges: ${gapAnalysis.bridgeRecommendations.joinToString(", ") { it.skillName }}")
                }
            }
            if (pathResponse != null) {
                val completedNames = pathResponse.path.steps
                    .filter { it.status == StepStatus.DONE }
                    .map { it.skillName }
                appendLine(
                    "Progress: ${pathResponse.progress.completionPercent}% " +
                        "(${pathResponse.progress.completedSteps}/${pathResponse.progress.totalSteps} units done)"
                )
                if (completedNames.isNotEmpty()) {
                    appendLine("Completed units: ${completedNames.joinToString(", ")}")
                }
                pathResponse.progress.nextStep?.let { next ->
                    appendLine("Current focus unit: ${next.skillName}")
                }
            }
            append("=============================")
        }
    }

    private fun formatChatHistory(history: List<ChatTurn>): String {
        val recent = history
            .mapNotNull { turn ->
                val text = turn.text.trim().take(400)
                if (text.isEmpty()) return@mapNotNull null
                val roleLabel = if (turn.role.equals("assistant", ignoreCase = true)) "AI" else "Learner"
                "$roleLabel: $text"
            }
            .takeLast(6)
        if (recent.isEmpty()) return ""
        return "Recent conversation:\n" + recent.joinToString("\n")
    }

    internal fun cleanJson(content: String): String {
        val stripped = content.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val firstBrace = stripped.indexOf('{')
        val lastBrace = stripped.lastIndexOf('}')
        return if (firstBrace >= 0 && lastBrace > firstBrace) {
            stripped.substring(firstBrace, lastBrace + 1).trim()
        } else {
            stripped
        }
    }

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
        focusQuestion: String?,
        history: List<ChatTurn> = emptyList()
    ): String {
        val remainingSteps = pathResponse.path.steps
            .filter { it.status != StepStatus.DONE && it.status != StepStatus.SKIPPED }
            .take(6)
            .joinToString("\n") { step ->
                "- Step ${step.order}: ${step.skillName} (prereqs: ${step.prerequisiteNames.ifEmpty { listOf("none") }.joinToString(", ")}, status: ${step.status}, completed sub-topics: ${step.completedSubTopics.size})"
            }

        return buildString {
            appendLine(buildProfileBrief(profile, gapAnalysis, pathResponse))
            appendLine("Upcoming steps:")
            appendLine(remainingSteps.ifBlank { "- All steps completed!" })
            val chatCtx = formatChatHistory(history)
            if (chatCtx.isNotBlank()) {
                appendLine(chatCtx)
            }
            if (!focusQuestion.isNullOrBlank()) {
                appendLine("Learner's latest question: ${focusQuestion.trim()}")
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
