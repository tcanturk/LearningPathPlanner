package com.learningpath.routes

import com.learningpath.agent.DeepSeekAgentService
import com.learningpath.agent.SwitchableLlmProvider
import com.learningpath.model.*
import com.learningpath.service.LearningPathService
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Application.configureRouting(
    service: LearningPathService,
    agentService: DeepSeekAgentService,
    switchableLlmProvider: SwitchableLlmProvider? = null
) {
    routing {
        staticResources("/", "static")

        route("/api") {
            get("/health") {
                call.respond(mapOf("status" to "ok"))
            }

            get("/skills") {
                call.respond(service.listSkills())
            }

            get("/profiles") {
                call.respond(service.listProfiles())
            }

            post("/profiles") {
                val req = call.receive<ProfileUpsertRequest>()
                val created = service.createOrUpdateProfile(null, req)
                call.respond(HttpStatusCode.Created, created)
            }

            get("/profiles/{id}") {
                val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                val profile = service.getProfile(id)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                call.respond(profile)
            }

            put("/profiles/{id}") {
                val id = call.parameters["id"] ?: return@put call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                if (service.getProfile(id) == null) {
                    return@put call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                }
                val req = call.receive<ProfileUpsertRequest>()
                val updated = service.createOrUpdateProfile(id, req)
                call.respond(updated)
            }

            delete("/profiles/{id}") {
                val id = call.parameters["id"] ?: return@delete call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                if (service.deleteProfile(id)) {
                    call.respond(HttpStatusCode.NoContent)
                } else {
                    call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                }
            }

            get("/profiles/{id}/gaps") {
                val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                call.respond(service.analyzeGaps(id))
            }

            post("/profiles/{id}/gaps/adjust") {
                val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                val req = call.receive<GapAdjustmentRequest>()
                call.respond(service.adjustGaps(id, req))
            }

            get("/profiles/{id}/path") {
                val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                val rebuild = call.request.queryParameters["rebuild"]?.toBooleanStrictOrNull() ?: false
                call.respond(service.generateOrGetPath(id, forceRebuild = rebuild))
            }

            patch("/profiles/{id}/path/steps/{stepId}") {
                val id = call.parameters["id"] ?: return@patch call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                val stepId = call.parameters["stepId"] ?: return@patch call.respond(HttpStatusCode.BadRequest, ApiError("Missing stepId"))
                val req = call.receive<StepStatusUpdateRequest>()
                call.respond(service.updateStepStatus(id, stepId, req.status, req.completedSubTopics))
            }

            post("/profiles/{id}/path/replan") {
                val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing id"))
                val req = call.receive<PathReplanRequest>()
                call.respond(service.replanPath(id, req))
            }

            get("/agent/status") {
                val base = agentService.status()
                call.respond(base.copy(mode = switchableLlmProvider?.mode ?: LlmTestMode.OK))
            }

            post("/agent/mode") {
                val switcher = switchableLlmProvider
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("LLM test mode switcher is not enabled"))
                val req = call.receive<AgentModeUpdateRequest>()
                switcher.switchMode(req.mode)
                call.respond(agentService.status().copy(mode = switcher.mode))
            }

            post("/agent/recommend") {
                val req = call.receive<AgentRecommendRequest>()
                val profile = service.getProfile(req.profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val gaps = service.analyzeGaps(req.profileId)
                val path = service.generateOrGetPath(req.profileId)
                val recommendation = agentService.recommend(profile, gaps, path, req.focusQuestion, req.history)
                call.respond(recommendation)
            }

            post("/agent/extract-skills") {
                val req = call.receive<SkillExtractRequest>()
                val catalog = service.listSkills().map { SkillNode(it.id, it.name, it.parentId) }
                call.respond(agentService.extractSkillsFromSource(req, catalog))
            }

            post("/agent/extract-cv") {
                val multipart = call.receiveMultipart()
                var fileName = ""
                var fileBytes: ByteArray? = null
                multipart.forEachPart { part ->
                    if (part is PartData.FileItem) {
                        fileName = part.originalFileName.orEmpty().lowercase()
                        fileBytes = part.streamProvider().readBytes()
                    }
                    part.dispose()
                }
                val bytes = fileBytes ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing CV file"))
                val text = if (fileName.endsWith(".pdf")) {
                    runCatching { agentService.extractTextFromPdf(bytes) }
                        .getOrElse { return@post call.respond(HttpStatusCode.BadRequest, ApiError("Could not read PDF file")) }
                } else {
                    bytes.toString(Charsets.UTF_8)
                }
                val catalog = service.listSkills().map { SkillNode(it.id, it.name, it.parentId) }
                call.respond(agentService.extractSkillsFromSource(SkillExtractRequest(cvText = text), catalog))
            }

            post("/agent/gap-insights/{profileId}") {
                val profileId = call.parameters["profileId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing profileId"))
                val profile = service.getProfile(profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val gaps = service.analyzeGaps(profileId)
                call.respond(agentService.analyzeGapInsights(profile, gaps))
            }

            post("/agent/roadmap/{profileId}") {
                val profileId = call.parameters["profileId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing profileId"))
                val profile = service.getProfile(profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val pathResp = service.generateOrGetPath(profileId)
                val (refineResp, refinements) = agentService.refineRoadmap(profile, pathResp)
                val updatedPath = if (refinements.isNotEmpty()) {
                    service.applyRoadmapRefinements(profileId, refinements, "AI Roadmap refined: ${refineResp.summary}")
                } else {
                    pathResp
                }
                call.respond(refineResp.copy(updatedPath = updatedPath))
            }

            post("/agent/tutor/{profileId}/{stepId}") {
                val profileId = call.parameters["profileId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing profileId"))
                val stepId = call.parameters["stepId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing stepId"))
                val profile = service.getProfile(profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val pathResp = service.generateOrGetPath(profileId)
                val step = pathResp.path.steps.firstOrNull { it.id == stepId }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Step not found"))
                val req = runCatching { call.receive<TopicBreakdownRequest>() }.getOrDefault(TopicBreakdownRequest())
                val coreTopics = service.coreTopicsFor(step.skillId)
                val tutorResp = agentService.explainSkillTopics(profile, step, req.focusTopic, coreTopics, pathResp)
                val updatedPath = if (tutorResp.subTopics.isNotEmpty() && (!tutorResp.fallbackUsed || step.coreTopics.isEmpty() || req.parentTopicId != null)) {
                    service.saveGeneratedSubTopics(profileId, stepId, tutorResp.subTopics, req.parentTopicId)
                } else {
                    null
                }
                call.respond(tutorResp.copy(updatedPath = updatedPath))
            }

            post("/agent/teach/{profileId}/{stepId}") {
                val profileId = call.parameters["profileId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing profileId"))
                val stepId = call.parameters["stepId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing stepId"))
                val profile = service.getProfile(profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val pathResp = service.generateOrGetPath(profileId)
                val step = pathResp.path.steps.firstOrNull { it.id == stepId }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Step not found"))
                val req = call.receive<TeachTopicRequest>()
                call.respond(agentService.teachTopic(profile, step, req, pathResp))
            }

            post("/agent/playground/{profileId}/{stepId}") {
                val profileId = call.parameters["profileId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing profileId"))
                val stepId = call.parameters["stepId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing stepId"))
                val profile = service.getProfile(profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val pathResp = service.generateOrGetPath(profileId)
                val step = pathResp.path.steps.firstOrNull { it.id == stepId }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Step not found"))
                val req = call.receive<PlaygroundEvaluateRequest>()
                call.respond(agentService.evaluatePlayground(profile, step, req, pathResp))
            }

            post("/agent/quiz/{profileId}/{stepId}") {
                val profileId = call.parameters["profileId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing profileId"))
                val stepId = call.parameters["stepId"]
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("Missing stepId"))
                val profile = service.getProfile(profileId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Profile not found"))
                val pathResp = service.generateOrGetPath(profileId)
                val step = pathResp.path.steps.firstOrNull { it.id == stepId }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("Step not found"))
                val req = runCatching { call.receive<TopicBreakdownRequest>() }.getOrDefault(TopicBreakdownRequest())
                call.respond(agentService.generateQuiz(profile, step, req.focusTopic ?: step.skillName, pathResp))
            }
        }
    }
}
