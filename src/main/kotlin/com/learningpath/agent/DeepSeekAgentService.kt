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
        val endpoint = baseUrlProvider().trimEnd('/') + "/chat/completions"

        return try {
            val httpResponse = client.post(endpoint) {
                header(HttpHeaders.Authorization, "Bearer $apiKey")
                contentType(ContentType.Application.Json)
                setBody(
                    DeepSeekChatRequest(
                        model = modelName,
                        messages = listOf(
                            DeepSeekMessage(
                                role = "system",
                                content = """
                                    You are an expert technical learning coach.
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
                            ),
                            DeepSeekMessage(role = "user", content = prompt)
                        )
                    )
                )
            }

            if (!httpResponse.status.isSuccess()) {
                val errBody = runCatching { httpResponse.bodyAsText().take(200) }.getOrDefault("")
                return buildFallback(
                    profile = profile,
                    pathResponse = pathResponse,
                    focusQuestion = focusQuestion,
                    reason = "DeepSeek API returned HTTP ${httpResponse.status.value}${if (errBody.isNotBlank()) ": $errBody" else ""}"
                )
            }

            val chatResponse = httpResponse.body<DeepSeekChatResponse>()
            val content = chatResponse.choices.firstOrNull()?.message?.content?.trim().orEmpty()
            val cleaned = content
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

            val parsed = json.decodeFromString<DeepSeekStructuredPlan>(cleaned)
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
        val remainingSteps = pathResponse.path.steps
            .filter { it.status != StepStatus.DONE && it.status != StepStatus.SKIPPED }
            .take(6)
            .joinToString("\n") { step ->
                "- Step ${step.order}: ${step.skillName} (prereqs: ${step.prerequisiteNames.ifEmpty { listOf("none") }.joinToString(", ")}, status: ${step.status})"
            }

        return buildString {
            appendLine("Learner: ${profile.name}")
            if (profile.experienceSummary.isNotBlank()) {
                appendLine("Background: ${profile.experienceSummary}")
            }
            appendLine("Goal (${profile.goal.type}): ${profile.goal.title}")
            appendLine("Current skills: $currentSkillsText")
            appendLine("Missing skills count: ${gapAnalysis.missingSkills.count { !it.excluded }}")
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
