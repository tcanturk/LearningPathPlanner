package com.learningpath

import com.learningpath.agent.DeepSeekAgentService
import com.learningpath.agent.LlmProvider
import com.learningpath.model.*
import com.learningpath.repository.ProfileStorageRepository
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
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
                    "skill-gap analyst" in systemPrompt ->
                        """{"summary":"Focus on Docker next.","suggestedSkills":["Kubernetes"]}"""
                    "curriculum architect" in systemPrompt ->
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
}
