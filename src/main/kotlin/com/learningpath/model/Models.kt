package com.learningpath.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SkillNode(
    val id: Int,
    val name: String,
    @SerialName("parent_id")
    val parentId: Int? = null
)

@Serializable
data class SkillGraphNodeDto(
    val id: Int,
    val name: String,
    val parentId: Int? = null,
    val parentName: String? = null,
    val category: String = "general",
    val childrenCount: Int = 0
)

@Serializable
enum class SkillLevel(val rank: Int) {
    BEGINNER(1),
    INTERMEDIATE(2),
    ADVANCED(3)
}

@Serializable
enum class GoalType {
    ROLE,
    PROJECT,
    STACK
}

@Serializable
enum class StepStatus {
    PENDING,
    IN_PROGRESS,
    DONE,
    SKIPPED
}

@Serializable
data class UserSkill(
    val skillId: Int? = null,
    val name: String,
    val level: SkillLevel = SkillLevel.BEGINNER,
    val yearsExperience: Double = 0.0
)

@Serializable
data class UserSkillInput(
    val skillId: Int? = null,
    val name: String,
    val level: SkillLevel = SkillLevel.BEGINNER,
    val yearsExperience: Double = 0.0
)

@Serializable
data class LearningGoal(
    val title: String,
    val type: GoalType = GoalType.ROLE,
    val targetSkillIds: List<Int> = emptyList(),
    val customSkills: List<String> = emptyList()
)

@Serializable
data class LearningGoalInput(
    val title: String,
    val type: GoalType = GoalType.ROLE,
    val targetSkillIds: List<Int> = emptyList(),
    val customSkills: List<String> = emptyList()
)

@Serializable
data class UserProfile(
    val id: String,
    val name: String,
    val experienceSummary: String = "",
    val currentSkills: List<UserSkill> = emptyList(),
    val goal: LearningGoal,
    val excludedGapKeys: List<String> = emptyList(),
    val addedGapSkills: List<String> = emptyList(),
    val updatedAt: String
)

@Serializable
data class ProfileUpsertRequest(
    val name: String,
    val experienceSummary: String = "",
    val currentSkills: List<UserSkillInput> = emptyList(),
    val goal: LearningGoalInput
)

@Serializable
data class GapSkill(
    val key: String,
    val skillId: Int? = null,
    val name: String,
    val parentId: Int? = null,
    val parentName: String? = null,
    val reason: String,
    val similarityScore: Double = 0.0,
    val similarityReason: String = "",
    val isCustom: Boolean = false,
    val excluded: Boolean = false
)

@Serializable
data class GapAnalysisResult(
    val profileId: String,
    val goalTitle: String,
    val goalType: GoalType,
    val knownSkills: List<String>,
    val missingSkills: List<GapSkill>,
    val bridgeRecommendations: List<BridgeRecommendation> = emptyList(),
    val excludedGapKeys: List<String>,
    val addedGapSkills: List<String>
)

@Serializable
data class BridgeRecommendation(
    val skillName: String,
    val replacesOrFrom: String,
    val reason: String
)

@Serializable
data class GapAdjustmentRequest(
    val addSkills: List<String> = emptyList(),
    val removeSkillKeys: List<String> = emptyList(),
    val restoreSkillKeys: List<String> = emptyList()
)

@Serializable
data class LearningStep(
    val id: String,
    val order: Int,
    val skillId: Int? = null,
    val parentId: Int? = null,
    val skillName: String,
    val category: String = "general",
    val prerequisiteNames: List<String> = emptyList(),
    val targetLevel: SkillLevel = SkillLevel.INTERMEDIATE,
    val estimatedHours: Int = 8,
    val similarityScore: Double = 0.0,
    val similarityReason: String = "",
    val milestoneNote: String = "",
    val status: StepStatus = StepStatus.PENDING,
    val coreTopics: List<SubTopicLesson> = emptyList(),
    val completedSubTopics: List<String> = emptyList(),
    val isCustom: Boolean = false
)

@Serializable
data class LearningPath(
    val profileId: String,
    val goalTitle: String,
    val steps: List<LearningStep>,
    val changeLog: List<String> = emptyList(),
    val updatedAt: String
)

@Serializable
data class ProgressSummary(
    val profileId: String,
    val totalSteps: Int,
    val completedSteps: Int,
    val skippedSteps: Int,
    val remainingSteps: Int,
    val completionPercent: Int,
    val nextStep: LearningStep? = null,
    val isCompleted: Boolean,
    val changeImpactNote: String
)

@Serializable
data class LearningPathResponse(
    val path: LearningPath,
    val progress: ProgressSummary
)

@Serializable
data class StepStatusUpdateRequest(
    val status: StepStatus,
    val completedSubTopics: List<String>? = null
)

@Serializable
data class PathReplanRequest(
    val newGoal: LearningGoalInput? = null,
    val markKnownSkillIds: List<Int> = emptyList(),
    val addCustomSkills: List<String> = emptyList(),
    val removeStepIds: List<String> = emptyList()
)

@Serializable
data class ChatTurn(
    val role: String, // "user" | "assistant"
    val text: String
)

@Serializable
data class AgentRecommendRequest(
    val profileId: String,
    val focusQuestion: String? = null,
    val history: List<ChatTurn> = emptyList()
)

@Serializable
data class AgentStepAdvice(
    val skillName: String,
    val whyItMatters: String,
    val miniProject: String,
    val resources: List<String> = emptyList()
)

@Serializable
data class AgentPlanResponse(
    val source: String,
    val model: String,
    val summary: String,
    val advice: List<AgentStepAdvice>,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class SkillExtractRequest(
    val cvText: String = "",
    val websiteUrl: String? = null
)

@Serializable
data class ExtractedProfileDraft(
    val source: String,
    val experienceSummary: String,
    val skills: List<UserSkillInput>,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class TopicBreakdownRequest(
    val focusTopic: String? = null,
    val parentTopicId: String? = null
)

@Serializable
data class SubTopicLesson(
    val id: String = "",
    val title: String,
    val explanation: String,
    val example: String,
    val practiceTask: String,
    val dependsOn: List<String> = emptyList(),
    val children: List<SubTopicLesson> = emptyList()
)

@Serializable
data class SkillMetadataEntry(
    val skillId: Int,
    val name: String,
    val category: String = "general",
    val conceptTags: List<String> = emptyList(),
    val coreTopics: List<SubTopicLesson> = emptyList()
)

@Serializable
data class TopicBreakdownResponse(
    val source: String,
    val model: String,
    val skillName: String,
    val summary: String,
    val subTopics: List<SubTopicLesson>,
    val updatedPath: LearningPathResponse? = null,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
enum class LlmTestMode {
    OK,
    BROKEN,
    NO_LLM
}

@Serializable
data class AgentModeUpdateRequest(
    val mode: LlmTestMode
)

@Serializable
data class AgentStatusResponse(
    val enabled: Boolean,
    val provider: String,
    val model: String,
    val mode: LlmTestMode = LlmTestMode.OK
)

@Serializable
data class GapInsightsResponse(
    val source: String,
    val model: String,
    val summary: String,
    val suggestedSkills: List<String> = emptyList(),
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class RoadmapRefinementItem(
    val skillName: String,
    val estimatedHours: Int? = null,
    val milestoneNote: String? = null
)

@Serializable
data class RoadmapRefineResponse(
    val source: String,
    val model: String,
    val summary: String,
    val updatedPath: LearningPathResponse,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class TeachTopicRequest(
    val topicTitle: String,
    val question: String? = null,
    val history: List<ChatTurn> = emptyList()
)

@Serializable
data class TeachTopicResponse(
    val source: String,
    val model: String,
    val analogyFromKnown: String,
    val explanation: String,
    val codeExample: String,
    val commonPitfalls: List<String> = emptyList(),
    val answerToQuestion: String? = null,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class PlaygroundEvaluateRequest(
    val topicTitle: String,
    val exercisePrompt: String,
    val userCode: String
)

@Serializable
data class PlaygroundEvaluateResponse(
    val source: String,
    val model: String,
    val passed: Boolean,
    val simulatedOutput: String,
    val feedback: String,
    val hint: String? = null,
    val improvedSnippet: String? = null,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class QuizQuestion(
    val question: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String
)

@Serializable
data class TopicQuizResponse(
    val source: String,
    val model: String,
    val questions: List<QuizQuestion>,
    val fallbackUsed: Boolean,
    val fallbackReason: String? = null
)

@Serializable
data class ApiError(
    val error: String
)
