package com.learningpath

import com.learningpath.agent.DeepSeekAgentService
import com.learningpath.agent.OpenAiCompatibleLlmProvider
import com.learningpath.agent.SwitchableLlmProvider
import com.learningpath.model.ApiError
import com.learningpath.repository.ProfileStorageRepository
import com.learningpath.repository.SkillGraphRepository
import com.learningpath.routes.configureRouting
import com.learningpath.service.LearningPathService
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.callloging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import kotlinx.serialization.json.Json

fun main(args: Array<String>) {
    EngineMain.main(args)
}

fun Application.module(
    storageRepository: ProfileStorageRepository = ProfileStorageRepository(),
    switchableLlmProvider: SwitchableLlmProvider? = SwitchableLlmProvider(OpenAiCompatibleLlmProvider()),
    agentService: DeepSeekAgentService = DeepSeekAgentService(
        llmProvider = switchableLlmProvider ?: OpenAiCompatibleLlmProvider()
    )
) {
    val skillGraph = SkillGraphRepository()
    val service = LearningPathService(skillGraph, storageRepository)

    install(ContentNegotiation) {
        json(
            Json {
                prettyPrint = true
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        )
    }

    install(CallLogging)

    install(CORS) {
        anyHost()
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Patch)
        allowMethod(HttpMethod.Delete)
        allowHeader(HttpHeaders.ContentType)
    }

    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            val status = if (cause.message?.contains("not found", ignoreCase = true) == true) {
                HttpStatusCode.NotFound
            } else {
                HttpStatusCode.BadRequest
            }
            call.respond(status, ApiError(cause.message ?: "Bad request"))
        }
        exception<Throwable> { call, cause ->
            call.respond(HttpStatusCode.InternalServerError, ApiError(cause.message ?: "Internal server error"))
        }
    }

    configureRouting(service, agentService, switchableLlmProvider)
}
