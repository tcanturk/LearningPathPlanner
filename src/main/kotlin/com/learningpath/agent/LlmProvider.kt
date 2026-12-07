package com.learningpath.agent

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
import java.io.File

internal fun readEnvOrDotEnv(key: String): String? {
    System.getenv(key)?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    val dotEnv = File(".env")
    if (!dotEnv.exists()) return null
    return runCatching {
        dotEnv.readLines()
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .map { line ->
                val idx = line.indexOf('=')
                line.substring(0, idx).trim() to line.substring(idx + 1).trim().removeSurrounding("\"").removeSurrounding("'")
            }
            .firstOrNull { (k, _) -> k == key }
            ?.second
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

/**
 * Vendor-neutral interface for LLM JSON completions.
 * Swap providers (DeepSeek, OpenAI, Groq, Ollama, Anthropic, Gemini) by implementing this interface.
 */
interface LlmProvider {
    val providerName: String
    val modelName: String
    fun isConfigured(): Boolean
    suspend fun completeJson(systemPrompt: String, userPrompt: String): String
}

@Serializable
private data class ChatMessage(
    val role: String,
    val content: String
)

@Serializable
private data class ChatResponseFormat(
    val type: String = "json_object"
)

@Serializable
private data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.4,
    val response_format: ChatResponseFormat = ChatResponseFormat()
)

@Serializable
private data class ChatChoice(
    val message: ChatMessage
)

@Serializable
private data class ChatCompletionResponse(
    val choices: List<ChatChoice> = emptyList()
)

/**
 * REST adapter for any OpenAI-compatible /chat/completions endpoint
 * (DeepSeek, OpenAI, Groq, OpenRouter, Together, Mistral, Ollama).
 */
class OpenAiCompatibleLlmProvider(
    override val providerName: String = readEnvOrDotEnv("LLM_PROVIDER") ?: "deepseek",
    override val modelName: String = readEnvOrDotEnv("LLM_MODEL") ?: "deepseek-chat",
    private val apiKeyProvider: () -> String? = {
        readEnvOrDotEnv("LLM_API_KEY") ?: readEnvOrDotEnv("DEEPSEEK_API_KEY")
    },
    private val baseUrlProvider: () -> String = {
        readEnvOrDotEnv("LLM_BASE_URL")
            ?: readEnvOrDotEnv("DEEPSEEK_BASE_URL")
            ?: "https://api.deepseek.com"
    },
    engine: HttpClientEngine = CIO.create()
) : LlmProvider {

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

    override fun isConfigured(): Boolean = !apiKeyProvider()?.trim().isNullOrEmpty()

    override suspend fun completeJson(systemPrompt: String, userPrompt: String): String {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        require(apiKey.isNotEmpty()) { "$providerName API key is not configured" }

        val endpoint = baseUrlProvider().trimEnd('/') + "/chat/completions"
        val httpResponse = client.post(endpoint) {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(
                ChatCompletionRequest(
                    model = modelName,
                    messages = listOf(
                        ChatMessage(role = "system", content = systemPrompt),
                        ChatMessage(role = "user", content = userPrompt)
                    )
                )
            )
        }

        if (!httpResponse.status.isSuccess()) {
            val errBody = runCatching { httpResponse.bodyAsText().take(200) }.getOrDefault("")
            error("$providerName HTTP ${httpResponse.status.value}${if (errBody.isNotBlank()) ": $errBody" else ""}")
        }

        val chatResponse = httpResponse.body<ChatCompletionResponse>()
        return chatResponse.choices.firstOrNull()?.message?.content?.trim().orEmpty()
    }
}
