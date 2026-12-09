package com.learningpath

import com.learningpath.agent.DeepSeekAgentService
import com.learningpath.agent.LlmProvider
import com.learningpath.agent.SwitchableLlmProvider
import com.learningpath.model.*
import com.learningpath.repository.ProfileStorageRepository
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.config.*
import io.ktor.server.testing.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.*

class ApplicationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `health and skills endpoints return expected data`() = testApplication {
        environment { config = MapApplicationConfig() }
        application {
            module(storageRepository = ProfileStorageRepository(storageFile = null))
        }

        val healthRes = client.get("/api/health")
        assertEquals(HttpStatusCode.OK, healthRes.status)

        val skillsRes = client.get("/api/skills")
        assertEquals(HttpStatusCode.OK, skillsRes.status)
        val skills = json.decodeFromString<List<SkillGraphNodeDto>>(skillsRes.bodyAsText())
        assertEquals(100, skills.size)
        val nextJs = skills.firstOrNull { it.name == "Next.js" }
        assertNotNull(nextJs)
        assertEquals("Node.js", nextJs.parentName)
    }

    @Test
    fun `full lifecycle profile gap analysis learning path progress and replan`() = testApplication {
        environment { config = MapApplicationConfig() }
        application {
            module(storageRepository = ProfileStorageRepository(storageFile = null))
        }

        // 1. Create profile: knows JavaScript (7), wants Next.js (113, parent Node.js=33) + PostgreSQL (14, parent SQL=92)
        val createPayload = ProfileUpsertRequest(
            name = "Alex",
            experienceSummary = "1 year of frontend JS",
            currentSkills = listOf(UserSkillInput(skillId = 7, name = "JavaScript", level = SkillLevel.INTERMEDIATE, yearsExperience = 1.0)),
            goal = LearningGoalInput(
                title = "Full-Stack Next.js Developer",
                type = GoalType.ROLE,
                targetSkillIds = listOf(113, 14)
            )
        )
        val createRes = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(createPayload))
        }
        assertEquals(HttpStatusCode.Created, createRes.status)
        val profile = json.decodeFromString<UserProfile>(createRes.bodyAsText())

        // 2. Gap analysis should include Node.js (prereq), Next.js, SQL (prereq), PostgreSQL, and NOT JavaScript
        val gapRes = client.get("/api/profiles/${profile.id}/gaps")
        assertEquals(HttpStatusCode.OK, gapRes.status)
        val gaps = json.decodeFromString<GapAnalysisResult>(gapRes.bodyAsText())
        val gapNames = gaps.missingSkills.map { it.name }
        assertTrue("Node.js" in gapNames)
        assertTrue("Next.js" in gapNames)
        assertTrue("SQL" in gapNames)
        assertTrue("PostgreSQL" in gapNames)
        assertFalse("JavaScript" in gapNames)

        // Verify 0.0-1.0 similarity scoring: Node.js (child of known JavaScript) > SQL (unrelated)
        val nodeGap = gaps.missingSkills.first { it.name == "Node.js" }
        val sqlGap = gaps.missingSkills.first { it.name == "SQL" }
        assertTrue(nodeGap.similarityScore in 0.0..1.0)
        assertTrue(sqlGap.similarityScore in 0.0..1.0)
        assertTrue(nodeGap.similarityScore > sqlGap.similarityScore)

        // Add custom skill & remove SQL
        val adjustRes = client.post("/api/profiles/${profile.id}/gaps/adjust") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(GapAdjustmentRequest(addSkills = listOf("GraphQL"), removeSkillKeys = listOf("id:92"))))
        }
        assertEquals(HttpStatusCode.OK, adjustRes.status)
        val adjustedGaps = json.decodeFromString<GapAnalysisResult>(adjustRes.bodyAsText())
        assertTrue(adjustedGaps.missingSkills.any { it.name == "GraphQL" && !it.excluded })
        assertTrue(adjustedGaps.missingSkills.any { it.name == "SQL" && it.excluded })

        // 3. Learning path should order Node.js before Next.js
        val pathRes = client.get("/api/profiles/${profile.id}/path")
        assertEquals(HttpStatusCode.OK, pathRes.status)
        val pathResp = json.decodeFromString<LearningPathResponse>(pathRes.bodyAsText())
        val stepNames = pathResp.path.steps.map { it.skillName }
        assertTrue(stepNames.indexOf("Node.js") < stepNames.indexOf("Next.js"))

        // 4. Mark first step DONE and verify progress
        val firstStep = pathResp.path.steps.first()
        val patchRes = client.patch("/api/profiles/${profile.id}/path/steps/${firstStep.id}") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(StepStatusUpdateRequest(
                status = StepStatus.DONE,
                completedSubTopics = listOf("Core Concepts")
            )))
        }
        assertEquals(HttpStatusCode.OK, patchRes.status)
        val afterPatch = json.decodeFromString<LearningPathResponse>(patchRes.bodyAsText())
        assertEquals(1, afterPatch.progress.completedSteps)
        assertEquals(listOf("Core Concepts"), afterPatch.path.steps.first { it.id == firstStep.id }.completedSubTopics)
        assertNotNull(afterPatch.progress.nextStep)
        assertNotEquals(firstStep.id, afterPatch.progress.nextStep?.id)

        // Replan path with a new goal title
        val replanRes = client.post("/api/profiles/${profile.id}/path/replan") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(PathReplanRequest(
                newGoal = LearningGoalInput(
                    title = "Backend Platform Engineer",
                    type = GoalType.STACK,
                    targetSkillIds = listOf(113, 14)
                )
            )))
        }
        assertEquals(HttpStatusCode.OK, replanRes.status)
        val replanned = json.decodeFromString<LearningPathResponse>(replanRes.bodyAsText())
        assertEquals("Backend Platform Engineer", replanned.path.goalTitle)
        assertTrue(replanned.progress.changeImpactNote.contains("Backend Platform Engineer"))
    }

    @Test
    fun `agent uses deepseek when available and falls back gracefully on failure`() = testApplication {
        environment { config = MapApplicationConfig() }
        val mockSuccessEngine = MockEngine {
            respond(
                content = """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "{\"summary\":\"Focus on Node.js first.\",\"advice\":[{\"skillName\":\"Node.js\",\"whyItMatters\":\"Prerequisite for Next.js.\",\"miniProject\":\"Build a REST API\",\"resources\":[\"nodejs.org\"]}]}"
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val storage = ProfileStorageRepository(storageFile = null)
        val successAgent = DeepSeekAgentService(
            apiKeyProvider = { "test-key" },
            engine = mockSuccessEngine
        )

        application {
            module(storageRepository = storage, agentService = successAgent)
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Sam",
                goal = LearningGoalInput(title = "Next.js", targetSkillIds = listOf(113))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())

        val agentRes = client.post("/api/agent/recommend") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id)))
        }
        assertEquals(HttpStatusCode.OK, agentRes.status)
        val plan = json.decodeFromString<AgentPlanResponse>(agentRes.bodyAsText())
        assertEquals("deepseek", plan.source)
        assertFalse(plan.fallbackUsed)
        assertEquals("Focus on Node.js first.", plan.summary)
    }

    @Test
    fun `agent falls back when deepseek returns error`() = testApplication {
        environment { config = MapApplicationConfig() }
        val mockFailEngine = MockEngine {
            respond(
                content = """{"error":"rate limit"}""",
                status = HttpStatusCode.TooManyRequests,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val storage = ProfileStorageRepository(storageFile = null)
        val failingAgent = DeepSeekAgentService(
            apiKeyProvider = { "test-key" },
            engine = mockFailEngine
        )

        application {
            module(storageRepository = storage, agentService = failingAgent)
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Sam",
                goal = LearningGoalInput(title = "Next.js", targetSkillIds = listOf(113))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())

        val agentRes = client.post("/api/agent/recommend") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id)))
        }
        assertEquals(HttpStatusCode.OK, agentRes.status)
        val plan = json.decodeFromString<AgentPlanResponse>(agentRes.bodyAsText())
        assertEquals("fallback", plan.source)
        assertTrue(plan.fallbackUsed)
        assertTrue(plan.advice.isNotEmpty())
    }

    @Test
    fun `cv skill extraction and tutor topic breakdown support deepseek and fallback`() = testApplication {
        environment { config = MapApplicationConfig() }
        val mockEngine = MockEngine {
            respond(
                content = """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "{\"experienceSummary\":\"Backend dev\",\"skills\":[{\"name\":\"Python\",\"level\":\"ADVANCED\",\"yearsExperience\":3.0}]}"
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val storage = ProfileStorageRepository(storageFile = null)
        val agentWithKey = DeepSeekAgentService(apiKeyProvider = { "test-key" }, engine = mockEngine)
        application {
            module(storageRepository = storage, agentService = agentWithKey)
        }

        // DeepSeek CV extraction
        val extractRes = client.post("/api/agent/extract-skills") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(SkillExtractRequest(cvText = "3 years Python developer")))
        }
        assertEquals(HttpStatusCode.OK, extractRes.status)
        val extracted = json.decodeFromString<ExtractedProfileDraft>(extractRes.bodyAsText())
        assertEquals("deepseek", extracted.source)
        assertFalse(extracted.fallbackUsed)
        assertEquals("Python", extracted.skills.first().name)
        assertEquals(75, extracted.skills.first().skillId)

        // Create profile & trigger tutor fallback (mockEngine returns extraction JSON, so tutor JSON parse falls back cleanly)
        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Deniz",
                goal = LearningGoalInput(title = "Cloud", targetSkillIds = listOf(13))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
        val pathRes = client.get("/api/profiles/${profile.id}/path")
        val stepId = json.decodeFromString<LearningPathResponse>(pathRes.bodyAsText()).path.steps.first().id

        val tutorRes = client.post("/api/agent/tutor/${profile.id}/$stepId") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Containers")))
        }
        assertEquals(HttpStatusCode.OK, tutorRes.status)
        val tutor = json.decodeFromString<TopicBreakdownResponse>(tutorRes.bodyAsText())
        assertTrue(tutor.fallbackUsed)
        assertTrue(tutor.subTopics.any { it.title.contains("Dockerfiles") })
    }

    @Test
    fun `universal concept similarity scores Java to C# higher than unrelated skill`() = testApplication {
        environment { config = MapApplicationConfig() }
        application {
            module(storageRepository = ProfileStorageRepository(storageFile = null))
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Mert",
                currentSkills = listOf(UserSkillInput(skillId = 56, name = "Java", level = SkillLevel.ADVANCED, yearsExperience = 4.0)),
                goal = LearningGoalInput(title = "C# & Kubernetes", targetSkillIds = listOf(91, 88))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
        val gaps = json.decodeFromString<GapAnalysisResult>(client.get("/api/profiles/${profile.id}/gaps").bodyAsText())
        val csharp = gaps.missingSkills.first { it.name == "C#" }
        val k8s = gaps.missingSkills.first { it.name == "Kubernetes" }
        assertTrue(csharp.similarityScore >= 0.70, "Expected C# similarity >= 0.70 for Java dev, got ${csharp.similarityScore}")
        assertTrue(csharp.similarityScore > k8s.similarityScore)
    }

    @Test
    fun `skill_metadata covers all 100 skills with concept tags and core topics`() {
        val repo = com.learningpath.repository.SkillGraphRepository()
        assertEquals(100, repo.allSkills.size)
        for (skill in repo.allSkills) {
            val meta = repo.metadataFor(skill.id)
            assertNotNull(meta, "Missing metadata for ${skill.id}:${skill.name}")
            assertTrue(meta.conceptTags.isNotEmpty(), "Missing conceptTags for ${skill.name}")
            assertTrue(meta.coreTopics.isNotEmpty(), "Missing coreTopics for ${skill.name}")
        }
    }

    @Test
    fun `agent status, custom LlmProvider, gap insights, and roadmap refinement work with fallback`() = testApplication {
        environment { config = MapApplicationConfig() }

        val customProvider = object : LlmProvider {
            override val providerName = "custom-mock"
            override val modelName = "mock-v1"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String {
                return when {
                    systemPrompt.contains("skill gaps", ignoreCase = true) ->
                        """{"summary":"Focus on Docker next.","suggestedSkills":["Kubernetes"]}"""
                    systemPrompt.contains("learning roadmap", ignoreCase = true) ->
                        """{"summary":"Tailored 6h Docker ramp.","refinements":[{"skillName":"Docker","estimatedHours":6,"milestoneNote":"Containerize your existing API"}]}"""
                    else -> """{"summary":"Fallback test"}"""
                }
            }
        }

        val storage = ProfileStorageRepository(storageFile = null)
        application {
            module(storageRepository = storage, agentService = DeepSeekAgentService(llmProvider = customProvider))
        }

        val status = json.decodeFromString<AgentStatusResponse>(client.get("/api/agent/status").bodyAsText())
        assertTrue(status.enabled)
        assertEquals("custom-mock", status.provider)

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Ada",
                goal = LearningGoalInput(title = "Containers", targetSkillIds = listOf(13))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())

        val gapInsights = json.decodeFromString<GapInsightsResponse>(
            client.post("/api/agent/gap-insights/${profile.id}").bodyAsText()
        )
        assertFalse(gapInsights.fallbackUsed)
        assertEquals(listOf("Kubernetes"), gapInsights.suggestedSkills)

        val refined = json.decodeFromString<RoadmapRefineResponse>(
            client.post("/api/agent/roadmap/${profile.id}").bodyAsText()
        )
        assertFalse(refined.fallbackUsed)
        val dockerStep = refined.updatedPath.path.steps.first { it.skillName == "Docker" }
        assertEquals(6, dockerStep.estimatedHours)
        assertEquals("Containerize your existing API", dockerStep.milestoneNote)
    }

    @Test
    fun `agent status reports disabled when no API key is configured`() = testApplication {
        environment { config = MapApplicationConfig() }
        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                agentService = DeepSeekAgentService(apiKeyProvider = { null })
            )
        }
        val status = json.decodeFromString<AgentStatusResponse>(client.get("/api/agent/status").bodyAsText())
        assertFalse(status.enabled)
    }

    @Test
    fun `per-user file storage writes currentSkills before goal and cross-stack bridges work`() = testApplication {
        environment { config = MapApplicationConfig() }
        val tempDir = kotlin.io.path.createTempDirectory("lpp-users-test").toFile()
        try {
            val storage = ProfileStorageRepository(storageFile = tempDir)
            application {
                module(storageRepository = storage)
            }

            val created = client.post("/api/profiles") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(ProfileUpsertRequest(
                    name = "Tarik",
                    currentSkills = listOf(UserSkillInput(skillId = 91, name = "C#", level = SkillLevel.ADVANCED, yearsExperience = 4.0)),
                    goal = LearningGoalInput(title = "Move from C# to Kotlin", type = GoalType.STACK, targetSkillIds = listOf(124))
                )))
            }
            val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
            val gaps = json.decodeFromString<GapAnalysisResult>(client.get("/api/profiles/${profile.id}/gaps").bodyAsText())
            assertTrue(gaps.bridgeRecommendations.any { it.skillName == "Gradle" })
            assertTrue(gaps.bridgeRecommendations.any { it.skillName.contains("Ktor") })

            client.get("/api/profiles/${profile.id}/path")
            val userFile = java.io.File(tempDir, "${profile.id}.json")
            assertTrue(userFile.exists(), "Expected per-user file ${userFile.path}")
            val text = userFile.readText()
            assertTrue(text.indexOf("\"currentSkills\"") < text.indexOf("\"goal\""))
            assertTrue(text.indexOf("\"goal\"") < text.indexOf("\"learningPath\""))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `tutor generated sub-tasks are persisted on LearningStep and returned in path`() = testApplication {
        environment { config = MapApplicationConfig() }
        val tutorProvider = object : LlmProvider {
            override val providerName = "mock-tutor"
            override val modelName = "mock-v1"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String = """
                {
                  "summary": "Custom Kotlin sub-tasks for a C# engineer.",
                  "subTopics": [
                    { "title": "Null Safety & Data Classes", "explanation": "Replace nullable C# types.", "example": "data class Hero(val name: String)", "practiceTask": "Create 2 data classes." },
                    { "title": "Coroutines vs Task", "explanation": "Structured concurrency.", "example": "suspend fun load() = ...", "practiceTask": "Run 2 async calls." },
                    { "title": "Sealed Classes & When", "explanation": "Exhaustive branching.", "example": "sealed interface Result", "practiceTask": "Model API states." }
                  ]
                }
            """.trimIndent()
        }

        val tempDir = kotlin.io.path.createTempDirectory("lpp-tutor-save").toFile()
        try {
            val storage = ProfileStorageRepository(storageFile = tempDir)
            application {
                module(storageRepository = storage, agentService = DeepSeekAgentService(llmProvider = tutorProvider))
            }

            val created = client.post("/api/profiles") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(ProfileUpsertRequest(
                    name = "Deniz",
                    goal = LearningGoalInput(title = "Kotlin", targetSkillIds = listOf(124))
                )))
            }
            val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
            val initialPath = json.decodeFromString<LearningPathResponse>(client.get("/api/profiles/${profile.id}/path").bodyAsText())
            val stepId = initialPath.path.steps.first().id

            val tutorRes = json.decodeFromString<TopicBreakdownResponse>(
                client.post("/api/agent/tutor/${profile.id}/$stepId") {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Kotlin")))
                }.bodyAsText()
            )
            assertFalse(tutorRes.fallbackUsed)
            val updated = assertNotNull(tutorRes.updatedPath)
            assertEquals(3, updated.path.steps.first().coreTopics.size)

            // Verify persisted on reload from GET /api/profiles/{id}/path
            val reloadedPath = json.decodeFromString<LearningPathResponse>(client.get("/api/profiles/${profile.id}/path").bodyAsText())
            val savedTopics = reloadedPath.path.steps.first().coreTopics
            assertEquals(listOf("Null Safety & Data Classes", "Coroutines vs Task", "Sealed Classes & When"), savedTopics.map { it.title })
            assertEquals(listOf("t1"), savedTopics[1].dependsOn)
            assertEquals(listOf("t1"), savedTopics[2].dependsOn)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `interactive teach, code playground, and quick check quiz work with live provider and fallback`() = testApplication {
        environment { config = MapApplicationConfig() }
        val learningProvider = object : LlmProvider {
            override val providerName = "mock-playground"
            override val modelName = "mock-v1"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String = when {
                "interactive coding tutor" in systemPrompt ->
                    """{"analogyFromKnown":"Like C# switch expressions.","explanation":"Sealed interfaces allow exhaustive when.","codeExample":"sealed interface State","commonPitfalls":["Forgetting a branch"],"answerToQuestion":"Yes, compiler verifies it."}"""
                "code playground evaluator" in systemPrompt ->
                    """{"passed":true,"simulatedOutput":"Success(42)","feedback":"Clean idiomatic Kotlin!","hint":null,"improvedSnippet":null}"""
                "comprehension questions" in systemPrompt ->
                    """{"questions":[{"question":"What does sealed interface guarantee?","options":["Exhaustive when","Dynamic typing"],"correctIndex":0,"explanation":"Compiler knows all subtypes."}]}"""
                else -> "{}"
            }
        }

        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                agentService = DeepSeekAgentService(llmProvider = learningProvider)
            )
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Deniz",
                currentSkills = listOf(UserSkillInput(skillId = 91, name = "C#", level = SkillLevel.ADVANCED, yearsExperience = 3.0)),
                goal = LearningGoalInput(title = "Kotlin", targetSkillIds = listOf(124))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
        val path = json.decodeFromString<LearningPathResponse>(client.get("/api/profiles/${profile.id}/path").bodyAsText())
        val stepId = path.path.steps.first { it.skillName == "Kotlin" }.id

        val teach = json.decodeFromString<TeachTopicResponse>(
            client.post("/api/agent/teach/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TeachTopicRequest(topicTitle = "Sealed Classes", question = "Is when exhaustive?")))
            }.bodyAsText()
        )
        assertFalse(teach.fallbackUsed)
        assertTrue(teach.analogyFromKnown.contains("C#"))

        val pg = json.decodeFromString<PlaygroundEvaluateResponse>(
            client.post("/api/agent/playground/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(PlaygroundEvaluateRequest(
                    topicTitle = "Sealed Classes",
                    exercisePrompt = "Model ApiResult",
                    userCode = "sealed interface ApiResult { data class Ok(val v: Int): ApiResult }"
                )))
            }.bodyAsText()
        )
        assertFalse(pg.fallbackUsed)
        assertTrue(pg.passed)
        assertEquals("Success(42)", pg.simulatedOutput)

        val quiz = json.decodeFromString<TopicQuizResponse>(
            client.post("/api/agent/quiz/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Sealed Classes")))
            }.bodyAsText()
        )
        assertFalse(quiz.fallbackUsed)
        assertEquals(1, quiz.questions.size)
        assertEquals(0, quiz.questions.first().correctIndex)
    }

    @Test
    fun `all AI endpoints fall back cleanly on malformed non-JSON or HTTP 500 errors`() = testApplication {
        environment { config = MapApplicationConfig() }
        val brokenProvider = object : LlmProvider {
            override val providerName = "broken-mock"
            override val modelName = "mock-bad"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String =
                "Sorry, I am a language model and I decided not to output JSON today!"
        }

        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                agentService = DeepSeekAgentService(llmProvider = brokenProvider)
            )
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Ece",
                currentSkills = listOf(UserSkillInput(skillId = 91, name = "C#", level = SkillLevel.ADVANCED, yearsExperience = 3.0)),
                goal = LearningGoalInput(title = "Kotlin Backend", targetSkillIds = listOf(124))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
        val stepId = json.decodeFromString<LearningPathResponse>(
            client.get("/api/profiles/${profile.id}/path").bodyAsText()
        ).path.steps.first { it.skillName == "Kotlin" }.id

        val extract = json.decodeFromString<ExtractedProfileDraft>(
            client.post("/api/agent/extract-skills") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(SkillExtractRequest(cvText = "Experienced with Kotlin and Docker")))
            }.bodyAsText()
        )
        assertTrue(extract.fallbackUsed)
        assertTrue(extract.skills.any { it.name == "Kotlin" })

        val gapInsights = json.decodeFromString<GapInsightsResponse>(
            client.post("/api/agent/gap-insights/${profile.id}").bodyAsText()
        )
        assertTrue(gapInsights.fallbackUsed)
        assertTrue(gapInsights.summary.isNotBlank())

        val roadmap = json.decodeFromString<RoadmapRefineResponse>(
            client.post("/api/agent/roadmap/${profile.id}").bodyAsText()
        )
        assertTrue(roadmap.fallbackUsed)

        val tutor = json.decodeFromString<TopicBreakdownResponse>(
            client.post("/api/agent/tutor/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Coroutines")))
            }.bodyAsText()
        )
        assertTrue(tutor.fallbackUsed)
        assertTrue(tutor.subTopics.isNotEmpty())

        val coach = json.decodeFromString<AgentPlanResponse>(
            client.post("/api/agent/recommend") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id, focusQuestion = "Next step?")))
            }.bodyAsText()
        )
        assertTrue(coach.fallbackUsed)
        assertTrue(coach.advice.isNotEmpty())

        val teach = json.decodeFromString<TeachTopicResponse>(
            client.post("/api/agent/teach/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TeachTopicRequest(topicTitle = "Null Safety", question = "How does ?. work?")))
            }.bodyAsText()
        )
        assertTrue(teach.fallbackUsed)
        assertTrue(teach.explanation.isNotBlank())
        assertNotNull(teach.answerToQuestion)

        val pg = json.decodeFromString<PlaygroundEvaluateResponse>(
            client.post("/api/agent/playground/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(PlaygroundEvaluateRequest(
                    topicTitle = "Null Safety",
                    exercisePrompt = "Use safe call",
                    userCode = "val len = name?.length ?: 0\nprintln(len)"
                )))
            }.bodyAsText()
        )
        assertTrue(pg.fallbackUsed)
        assertTrue(pg.feedback.isNotBlank())

        val quiz = json.decodeFromString<TopicQuizResponse>(
            client.post("/api/agent/quiz/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Null Safety")))
            }.bodyAsText()
        )
        assertTrue(quiz.fallbackUsed)
        assertEquals(2, quiz.questions.size)
    }

    @Test
    fun `AI guardrails reject semantically empty or invalid payloads and clamp out-of-range values`() = testApplication {
        environment { config = MapApplicationConfig() }
        val quirkyProvider = object : LlmProvider {
            override val providerName = "quirky-mock"
            override val modelName = "mock-v2"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String = when {
                systemPrompt.contains("learning roadmap", ignoreCase = true) ->
                    "Sure! Here is your JSON:\n{\"summary\":\"Clamped roadmap\",\"refinements\":[{\"skillName\":\"Kotlin\",\"estimatedHours\":999,\"milestoneNote\":\"Focus on coroutines\"}]}\nHope this helps!"
                systemPrompt.contains("Extract verified technical skills", ignoreCase = true) ->
                    """{"experienceSummary":"Dev","skills":[{"name":"Python","level":"NINJA","yearsExperience":-5.0}]}"""
                systemPrompt.contains("sub-topics", ignoreCase = true) ->
                    """{"summary":"Empty list","subTopics":[]}"""
                systemPrompt.contains("interactive coding tutor", ignoreCase = true) ->
                    """{"analogyFromKnown":"ok","explanation":"   "}"""
                systemPrompt.contains("code playground evaluator", ignoreCase = true) ->
                    """{"passed":true,"simulatedOutput":"ok","feedback":""}"""
                systemPrompt.contains("comprehension questions", ignoreCase = true) ->
                    """{"questions":[{"question":"Bad Q","options":["OnlyOne"],"correctIndex":99,"explanation":""}]}"""
                else -> """{"summary":""}"""
            }
        }

        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                agentService = DeepSeekAgentService(llmProvider = quirkyProvider)
            )
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Can",
                goal = LearningGoalInput(title = "Kotlin", targetSkillIds = listOf(124))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
        val stepId = json.decodeFromString<LearningPathResponse>(
            client.get("/api/profiles/${profile.id}/path").bodyAsText()
        ).path.steps.first { it.skillName == "Kotlin" }.id

        // Prose-wrapped JSON parses cleanly AND clamps estimatedHours=999 -> 40
        val roadmap = json.decodeFromString<RoadmapRefineResponse>(
            client.post("/api/agent/roadmap/${profile.id}").bodyAsText()
        )
        assertFalse(roadmap.fallbackUsed)
        assertEquals(40, roadmap.updatedPath.path.steps.first { it.skillName == "Kotlin" }.estimatedHours)

        // Unknown skill level -> INTERMEDIATE and negative years -> 0.0
        val extract = json.decodeFromString<ExtractedProfileDraft>(
            client.post("/api/agent/extract-skills") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(SkillExtractRequest(cvText = "Python engineer")))
            }.bodyAsText()
        )
        assertFalse(extract.fallbackUsed)
        assertEquals(SkillLevel.INTERMEDIATE, extract.skills.first().level)
        assertEquals(0.0, extract.skills.first().yearsExperience)

        // Semantically empty / invalid payloads trigger deterministic fallback
        assertTrue(json.decodeFromString<TopicBreakdownResponse>(
            client.post("/api/agent/tutor/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Kotlin")))
            }.bodyAsText()
        ).fallbackUsed)

        assertTrue(json.decodeFromString<TeachTopicResponse>(
            client.post("/api/agent/teach/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TeachTopicRequest(topicTitle = "Coroutines")))
            }.bodyAsText()
        ).fallbackUsed)

        assertTrue(json.decodeFromString<PlaygroundEvaluateResponse>(
            client.post("/api/agent/playground/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(PlaygroundEvaluateRequest(
                    topicTitle = "Coroutines",
                    exercisePrompt = "Launch coroutine",
                    userCode = "suspend fun fetch() = delay(100)"
                )))
            }.bodyAsText()
        ).fallbackUsed)

        assertTrue(json.decodeFromString<TopicQuizResponse>(
            client.post("/api/agent/quiz/${profile.id}/$stepId") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Coroutines")))
            }.bodyAsText()
        ).fallbackUsed)
    }

    @Test
    fun `canonical learner profile brief and chat history are passed into AI prompts`() = testApplication {
        environment { config = MapApplicationConfig() }
        val capturedPrompts = mutableListOf<Pair<String, String>>()
        val spyProvider = object : LlmProvider {
            override val providerName = "spy-mock"
            override val modelName = "mock-spy"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String {
                capturedPrompts += systemPrompt to userPrompt
                return when {
                    systemPrompt.contains("interactive coding tutor", ignoreCase = true) ->
                        """{"analogyFromKnown":"Like C#","explanation":"Kotlin val is immutable.","codeExample":"val x = 1","commonPitfalls":["Reassigning val"],"answerToQuestion":"Use var if mutable."}"""
                    systemPrompt.contains("learning coaching", ignoreCase = true) ->
                        """{"summary":"Continue with Kotlin.","advice":[{"skillName":"Kotlin","whyItMatters":"Core language","miniProject":"CLI tool","resources":["kotlinlang.org"]}]}"""
                    systemPrompt.contains("comprehension questions", ignoreCase = true) ->
                        """{"questions":[{"question":"Which is immutable?","options":["val","var"],"correctIndex":0,"explanation":"val is read-only."}]}"""
                    else ->
                        """{"passed":true,"simulatedOutput":"1","feedback":"Good!"}"""
                }
            }
        }

        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                agentService = DeepSeekAgentService(llmProvider = spyProvider)
            )
        }

        val created = client.post("/api/profiles") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Deniz",
                experienceSummary = "4 years C# backend",
                currentSkills = listOf(UserSkillInput(skillId = 91, name = "C#", level = SkillLevel.ADVANCED, yearsExperience = 4.0)),
                goal = LearningGoalInput(title = "Kotlin Backend", targetSkillIds = listOf(124))
            )))
        }
        val profile = json.decodeFromString<UserProfile>(created.bodyAsText())
        val stepId = json.decodeFromString<LearningPathResponse>(
            client.get("/api/profiles/${profile.id}/path").bodyAsText()
        ).path.steps.first { it.skillName == "Kotlin" }.id

        client.post("/api/agent/teach/${profile.id}/$stepId") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(TeachTopicRequest(
                topicTitle = "Variables",
                question = "When should I use var?",
                history = listOf(
                    ChatTurn("user", "What is val?"),
                    ChatTurn("assistant", "val is read-only like readonly in C#.")
                )
            )))
        }

        client.post("/api/agent/recommend") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(AgentRecommendRequest(
                profileId = profile.id,
                focusQuestion = "And after that?",
                history = listOf(
                    ChatTurn("user", "What should I study first?"),
                    ChatTurn("assistant", "Start with Kotlin null safety.")
                )
            )))
        }

        client.post("/api/agent/quiz/${profile.id}/$stepId") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Variables")))
        }

        assertEquals(3, capturedPrompts.size)
        capturedPrompts.forEach { (sysPrompt, userPrompt) ->
            assertTrue("Known skills: C# (advanced)" in sysPrompt, "Missing learner context in systemPrompt: $sysPrompt")
            assertTrue("Background provided by learner/CV: 4 years C# backend" in sysPrompt)
            assertTrue("=== LEARNER PROFILE BRIEF ===" in userPrompt, "Missing profile brief in userPrompt: $userPrompt")
            assertTrue("4 years C# backend" in userPrompt)
            assertTrue("C# (advanced, 4.0y)" in userPrompt)
            assertTrue("Kotlin Backend" in userPrompt)
        }
        assertTrue("What is val?" in capturedPrompts[0].second)
        assertTrue("Start with Kotlin null safety." in capturedPrompts[1].second)
    }

    @Test
    fun `backend CRUD, 400 and 404 errors, restore gaps, CV upload, nested sub-steps, and playground validator work`() = testApplication {
        environment { config = MapApplicationConfig() }
        val nestedTutorProvider = object : LlmProvider {
            override val providerName = "mock-nested"
            override val modelName = "mock-v1"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String = """
                {
                  "summary": "2 nested sub-steps.",
                  "subTopics": [
                    { "title": "Child Step A", "explanation": "First nested concept.", "example": "val a = 1", "practiceTask": "Try A" },
                    { "title": "Child Step B", "explanation": "Second nested concept.", "example": "val b = 2", "practiceTask": "Try B" }
                  ]
                }
            """.trimIndent()
        }

        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                agentService = DeepSeekAgentService(llmProvider = nestedTutorProvider)
            )
        }

        // 404 on unknown profile
        assertEquals(HttpStatusCode.NotFound, client.get("/api/profiles/missing-id").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/profiles/missing-id/gaps").status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/agent/gap-insights/missing-id").status)

        // Create -> PUT update -> verify updated
        val created = json.decodeFromString<UserProfile>(
            client.post("/api/profiles") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(ProfileUpsertRequest(
                    name = "Original",
                    goal = LearningGoalInput(title = "Old Goal", targetSkillIds = listOf(124))
                )))
            }.bodyAsText()
        )
        val updatedRes = client.put("/api/profiles/${created.id}") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ProfileUpsertRequest(
                name = "Updated Name",
                goal = LearningGoalInput(title = "Updated Goal", targetSkillIds = listOf(124, 14))
            )))
        }
        assertEquals(HttpStatusCode.OK, updatedRes.status)
        val updatedProfile = json.decodeFromString<UserProfile>(updatedRes.bodyAsText())
        assertEquals("Updated Name", updatedProfile.name)
        assertEquals("Updated Goal", updatedProfile.goal.title)

        // Remove then restore a gap skill
        client.post("/api/profiles/${created.id}/gaps/adjust") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(GapAdjustmentRequest(removeSkillKeys = listOf("id:92"))))
        }
        val restored = json.decodeFromString<GapAnalysisResult>(
            client.post("/api/profiles/${created.id}/gaps/adjust") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(GapAdjustmentRequest(restoreSkillKeys = listOf("id:92"))))
            }.bodyAsText()
        )
        assertTrue(restored.missingSkills.any { it.name == "SQL" && !it.excluded })

        // 404 on unknown step
        assertEquals(
            HttpStatusCode.NotFound,
            client.patch("/api/profiles/${created.id}/path/steps/non-existent-step") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(StepStatusUpdateRequest(status = StepStatus.DONE)))
            }.status
        )

        // Nested sub-steps saved under parentTopicId without overwriting sibling top-level topics
        val path = json.decodeFromString<LearningPathResponse>(
            client.get("/api/profiles/${created.id}/path").bodyAsText()
        )
        val kotlinStep = path.path.steps.first { it.skillName == "Kotlin" }
        val originalTopCount = kotlinStep.coreTopics.size
        val parentTopicId = kotlinStep.coreTopics.first().id
        val nestedResp = json.decodeFromString<TopicBreakdownResponse>(
            client.post("/api/agent/tutor/${created.id}/${kotlinStep.id}") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "Basics", parentTopicId = parentTopicId)))
            }.bodyAsText()
        )
        val afterNested = assertNotNull(nestedResp.updatedPath).path.steps.first { it.id == kotlinStep.id }
        assertEquals(originalTopCount, afterNested.coreTopics.size)
        assertEquals(listOf("Child Step A", "Child Step B"), afterNested.coreTopics.first { it.id == parentTopicId }.children.map { it.title })

        // Playground short-code validator rejects < 8 chars deterministically
        val shortPg = json.decodeFromString<PlaygroundEvaluateResponse>(
            client.post("/api/agent/playground/${created.id}/${kotlinStep.id}") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(PlaygroundEvaluateRequest(
                    topicTitle = "Basics",
                    exercisePrompt = "Write function",
                    userCode = "val x"
                )))
            }.bodyAsText()
        )
        assertFalse(shortPg.passed)
        assertEquals("validator", shortPg.source)

        // Multipart CV upload (.txt) works; missing file returns 400
        val cvUploadRes = client.submitFormWithBinaryData(
            url = "/api/agent/extract-cv",
            formData = formData {
                append("file", "Senior engineer skilled in Kotlin, Docker, and PostgreSQL".toByteArray(), Headers.build {
                    append(HttpHeaders.ContentType, "text/plain")
                    append(HttpHeaders.ContentDisposition, "filename=\"resume.txt\"")
                })
            }
        )
        assertEquals(HttpStatusCode.OK, cvUploadRes.status)
        val cvDraft = json.decodeFromString<ExtractedProfileDraft>(cvUploadRes.bodyAsText())
        assertTrue(cvDraft.skills.any { it.name == "Kotlin" })

        val emptyUploadRes = client.submitFormWithBinaryData(url = "/api/agent/extract-cv", formData = emptyList())
        assertEquals(HttpStatusCode.BadRequest, emptyUploadRes.status)

        // Add custom skill with slash & spaces -> stepId must be URL-safe (no 404 on AI tutor)
        client.post("/api/profiles/${created.id}/gaps/adjust") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(GapAdjustmentRequest(addSkills = listOf("TensorFlow Lite / ML Kit"))))
        }
        val pathWithSlash = json.decodeFromString<LearningPathResponse>(
            client.get("/api/profiles/${created.id}/path?rebuild=true").bodyAsText()
        )
        val slashStep = pathWithSlash.path.steps.first { it.skillName == "TensorFlow Lite / ML Kit" }
        assertFalse("/" in slashStep.id)
        assertFalse(" " in slashStep.id)
        val slashTutorRes = client.post("/api/agent/tutor/${created.id}/${slashStep.id}") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(TopicBreakdownRequest(focusTopic = "On-device inference", parentTopicId = "t1")))
        }
        assertEquals(HttpStatusCode.OK, slashTutorRes.status)
        val slashTutor = json.decodeFromString<TopicBreakdownResponse>(slashTutorRes.bodyAsText())
        val updatedSlashStep = assertNotNull(slashTutor.updatedPath).path.steps.first { it.id == slashStep.id }
        assertEquals(2, updatedSlashStep.coreTopics.size)
        assertEquals(listOf("t1", "t2"), updatedSlashStep.coreTopics.map { it.id })

        // DELETE profile -> 204 then 404
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/profiles/${created.id}").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/profiles/${created.id}").status)
    }

    @Test
    fun `agent test mode switches cleanly between OK, BROKEN, and NO_LLM`() = testApplication {
        environment { config = MapApplicationConfig() }
        val healthyProvider = object : LlmProvider {
            override val providerName = "mock-ok"
            override val modelName = "ok-v1"
            override fun isConfigured() = true
            override suspend fun completeJson(systemPrompt: String, userPrompt: String): String =
                """{"summary":"Live OK coach reply.","advice":[{"skillName":"Kotlin","whyItMatters":"Core","miniProject":"CLI","resources":["kotlinlang.org"]}]}"""
        }

        val switcher = SwitchableLlmProvider(healthyProvider)
        application {
            module(
                storageRepository = ProfileStorageRepository(storageFile = null),
                switchableLlmProvider = switcher,
                agentService = DeepSeekAgentService(llmProvider = switcher)
            )
        }

        val profile = json.decodeFromString<UserProfile>(
            client.post("/api/profiles") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(ProfileUpsertRequest(
                    name = "TestUser",
                    goal = LearningGoalInput(title = "Kotlin", targetSkillIds = listOf(124))
                )))
            }.bodyAsText()
        )

        // 1. NO_LLM disables AI and uses deterministic fallback
        val noLlmStatus = json.decodeFromString<AgentStatusResponse>(
            client.post("/api/agent/mode") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentModeUpdateRequest(LlmTestMode.NO_LLM)))
            }.bodyAsText()
        )
        assertFalse(noLlmStatus.enabled)
        assertEquals(LlmTestMode.NO_LLM, noLlmStatus.mode)

        val noLlmCoach = json.decodeFromString<AgentPlanResponse>(
            client.post("/api/agent/recommend") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id)))
            }.bodyAsText()
        )
        assertTrue(noLlmCoach.fallbackUsed)

        // 2. BROKEN keeps AI UI active, alternates garbage response and no-response error -> both fall back safely
        val brokenStatus = json.decodeFromString<AgentStatusResponse>(
            client.post("/api/agent/mode") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentModeUpdateRequest(LlmTestMode.BROKEN)))
            }.bodyAsText()
        )
        assertTrue(brokenStatus.enabled)
        assertEquals(LlmTestMode.BROKEN, brokenStatus.mode)

        val brokenCall1 = json.decodeFromString<AgentPlanResponse>(
            client.post("/api/agent/recommend") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id)))
            }.bodyAsText()
        )
        assertTrue(brokenCall1.fallbackUsed)

        val brokenCall2 = json.decodeFromString<AgentPlanResponse>(
            client.post("/api/agent/recommend") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id)))
            }.bodyAsText()
        )
        assertTrue(brokenCall2.fallbackUsed)
        assertTrue(brokenCall2.fallbackReason?.contains("Simulated Broken LLM") == true)

        // 3. Back to OK restores live provider
        val okStatus = json.decodeFromString<AgentStatusResponse>(
            client.post("/api/agent/mode") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentModeUpdateRequest(LlmTestMode.OK)))
            }.bodyAsText()
        )
        assertTrue(okStatus.enabled)
        assertEquals(LlmTestMode.OK, okStatus.mode)

        val okCoach = json.decodeFromString<AgentPlanResponse>(
            client.post("/api/agent/recommend") {
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(AgentRecommendRequest(profileId = profile.id)))
            }.bodyAsText()
        )
        assertFalse(okCoach.fallbackUsed)
        assertEquals("Live OK coach reply.", okCoach.summary)
    }
}
