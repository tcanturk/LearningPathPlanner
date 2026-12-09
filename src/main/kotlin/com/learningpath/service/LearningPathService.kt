package com.learningpath.service

import com.learningpath.model.*
import com.learningpath.repository.ProfileStorageRepository
import com.learningpath.repository.SkillGraphRepository
import java.time.Instant
import java.util.UUID

class LearningPathService(
    private val skillGraph: SkillGraphRepository,
    private val storage: ProfileStorageRepository
) {
    fun listSkills(): List<SkillGraphNodeDto> = skillGraph.toGraphDtos()

    fun coreTopicsFor(skillId: Int?): List<SubTopicLesson> =
        skillGraph.metadataFor(skillId)?.coreTopics ?: emptyList()

    fun listProfiles(): List<UserProfile> = storage.listProfiles()

    fun getProfile(profileId: String): UserProfile? = storage.getProfile(profileId)

    fun createOrUpdateProfile(existingId: String?, request: ProfileUpsertRequest): UserProfile {
        val now = Instant.now().toString()
        val existing = existingId?.let { storage.getProfile(it) }
        val normalizedSkills = request.currentSkills.mapNotNull { input ->
            val trimmedName = input.name.trim()
            val resolvedNode = input.skillId?.let { skillGraph.findById(it) }
                ?: trimmedName.takeIf { it.isNotEmpty() }?.let { skillGraph.findByName(it) }
            val finalName = resolvedNode?.name ?: trimmedName
            if (finalName.isEmpty()) return@mapNotNull null
            UserSkill(
                skillId = resolvedNode?.id ?: input.skillId,
                name = finalName,
                level = input.level,
                yearsExperience = input.yearsExperience.coerceAtLeast(0.0)
            )
        }.distinctBy { it.skillId?.toString() ?: it.name.lowercase() }

        val normalizedGoal = LearningGoal(
            title = request.goal.title.trim().ifEmpty { "Custom Learning Goal" },
            type = request.goal.type,
            targetSkillIds = request.goal.targetSkillIds.filter { skillGraph.findById(it) != null }.distinct(),
            customSkills = request.goal.customSkills.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        )

        val profile = UserProfile(
            id = existing?.id ?: UUID.randomUUID().toString().take(8),
            name = request.name.trim().ifEmpty { "Learner" },
            experienceSummary = request.experienceSummary.trim(),
            currentSkills = normalizedSkills,
            goal = normalizedGoal,
            excludedGapKeys = existing?.excludedGapKeys ?: emptyList(),
            addedGapSkills = existing?.addedGapSkills ?: emptyList(),
            updatedAt = now
        )
        return storage.saveProfile(profile)
    }

    fun deleteProfile(profileId: String): Boolean = storage.deleteProfile(profileId)

    fun analyzeGaps(profileId: String): GapAnalysisResult {
        val profile = storage.getProfile(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        return computeGaps(profile)
    }

    fun adjustGaps(profileId: String, request: GapAdjustmentRequest): GapAnalysisResult {
        val profile = storage.getProfile(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")

        val excluded = profile.excludedGapKeys.toMutableSet()
        excluded.addAll(request.removeSkillKeys.map { it.trim() }.filter { it.isNotEmpty() })
        excluded.removeAll(request.restoreSkillKeys.map { it.trim() }.toSet())

        val added = profile.addedGapSkills.toMutableList()
        request.addSkills.map { it.trim() }.filter { it.isNotEmpty() }.forEach { skillName ->
            val key = skillGraph.findByName(skillName)?.let { "id:${it.id}" }
                ?: "custom:${skillName.lowercase()}"
            excluded.remove(key)
            if (added.none { it.equals(skillName, ignoreCase = true) }) {
                added.add(skillName)
            }
        }

        // If a custom added skill was removed via removeSkillKeys, drop it from addedGapSkills too
        val removedCustomLower = excluded
            .filter { it.startsWith("custom:") }
            .map { it.removePrefix("custom:") }
            .toSet()
        added.removeAll { it.lowercase() in removedCustomLower }

        val updated = profile.copy(
            excludedGapKeys = excluded.toList(),
            addedGapSkills = added,
            updatedAt = Instant.now().toString()
        )
        storage.saveProfile(updated)
        return computeGaps(updated)
    }

    fun generateOrGetPath(profileId: String, forceRebuild: Boolean = false): LearningPathResponse {
        val profile = storage.getProfile(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        val existing = storage.getPath(profileId)
        if (existing != null && !forceRebuild) {
            return LearningPathResponse(existing, computeProgress(existing))
        }
        val rebuilt = buildLearningPath(
            profile = profile,
            previousPath = existing,
            changeNote = if (existing == null) "Initial learning path generated from gap analysis." else "Learning path regenerated from updated profile and gaps."
        )
        storage.savePath(rebuilt)
        return LearningPathResponse(rebuilt, computeProgress(rebuilt))
    }

    fun updateStepStatus(
        profileId: String,
        stepId: String,
        status: StepStatus,
        completedSubTopics: List<String>? = null
    ): LearningPathResponse {
        val existing = storage.getPath(profileId)
            ?: generateOrGetPath(profileId).path

        var found = false
        var targetName = ""
        val updatedSteps = existing.steps.map { step ->
            if (step.id == stepId) {
                found = true
                targetName = step.skillName
                step.copy(
                    status = status,
                    completedSubTopics = completedSubTopics ?: step.completedSubTopics
                )
            } else {
                step
            }
        }
        if (!found) {
            throw IllegalArgumentException("Step not found: $stepId")
        }

        val note = "Step '$targetName' marked as ${status.name}."
        val updatedPath = existing.copy(
            steps = updatedSteps,
            changeLog = (existing.changeLog + note).takeLast(10),
            updatedAt = Instant.now().toString()
        )
        storage.savePath(updatedPath)
        return LearningPathResponse(updatedPath, computeProgress(updatedPath))
    }

    fun replanPath(profileId: String, request: PathReplanRequest): LearningPathResponse {
        val profile = storage.getProfile(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        val existingPath = storage.getPath(profileId)

        val changes = mutableListOf<String>()
        var updatedProfile = profile

        if (request.newGoal != null) {
            val newGoal = LearningGoal(
                title = request.newGoal.title.trim().ifEmpty { profile.goal.title },
                type = request.newGoal.type,
                targetSkillIds = request.newGoal.targetSkillIds.filter { skillGraph.findById(it) != null }.distinct(),
                customSkills = request.newGoal.customSkills.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            )
            updatedProfile = updatedProfile.copy(goal = newGoal)
            changes.add("Goal updated to '${newGoal.title}'")
        }

        if (request.markKnownSkillIds.isNotEmpty()) {
            val current = updatedProfile.currentSkills.toMutableList()
            val addedNames = mutableListOf<String>()
            request.markKnownSkillIds.distinct().forEach { id ->
                val node = skillGraph.findById(id) ?: return@forEach
                if (current.none { it.skillId == id || it.name.equals(node.name, ignoreCase = true) }) {
                    current.add(UserSkill(skillId = node.id, name = node.name, level = SkillLevel.INTERMEDIATE))
                    addedNames.add(node.name)
                }
            }
            if (addedNames.isNotEmpty()) {
                updatedProfile = updatedProfile.copy(currentSkills = current)
                changes.add("Marked known: ${addedNames.joinToString(", ")}")
            }
        }

        if (request.addCustomSkills.isNotEmpty()) {
            val added = updatedProfile.addedGapSkills.toMutableList()
            request.addCustomSkills.map { it.trim() }.filter { it.isNotEmpty() }.forEach { name ->
                if (added.none { it.equals(name, ignoreCase = true) }) {
                    added.add(name)
                }
            }
            updatedProfile = updatedProfile.copy(addedGapSkills = added)
            changes.add("Added skills: ${request.addCustomSkills.joinToString(", ")}")
        }

        if (request.removeStepIds.isNotEmpty() && existingPath != null) {
            val excluded = updatedProfile.excludedGapKeys.toMutableSet()
            val removedNames = mutableListOf<String>()
            existingPath.steps.filter { it.id in request.removeStepIds }.forEach { step ->
                val key = step.skillId?.let { "id:$it" } ?: "custom:${step.skillName.lowercase()}"
                excluded.add(key)
                removedNames.add(step.skillName)
            }
            if (removedNames.isNotEmpty()) {
                updatedProfile = updatedProfile.copy(excludedGapKeys = excluded.toList())
                changes.add("Removed steps: ${removedNames.joinToString(", ")}")
            }
        }

        updatedProfile = updatedProfile.copy(updatedAt = Instant.now().toString())
        storage.saveProfile(updatedProfile)

        val changeSummary = if (changes.isEmpty()) {
            "Path replanned."
        } else {
            "Path replanned: ${changes.joinToString("; ")}."
        }
        val newPath = buildLearningPath(updatedProfile, existingPath, changeSummary)
        storage.savePath(newPath)
        return LearningPathResponse(newPath, computeProgress(newPath))
    }

    fun applyRoadmapRefinements(
        profileId: String,
        refinements: List<RoadmapRefinementItem>,
        summaryNote: String
    ): LearningPathResponse {
        val current = generateOrGetPath(profileId).path
        if (refinements.isEmpty()) {
            return LearningPathResponse(current, computeProgress(current))
        }
        val byName = refinements.associateBy { it.skillName.trim().lowercase() }
        val updatedSteps = current.steps.map { step ->
            val ref = byName[step.skillName.lowercase()]
            if (ref != null) {
                step.copy(
                    estimatedHours = ref.estimatedHours?.coerceIn(1, 200) ?: step.estimatedHours,
                    milestoneNote = ref.milestoneNote?.takeIf { it.isNotBlank() } ?: step.milestoneNote
                )
            } else {
                step
            }
        }
        val updated = current.copy(
            steps = updatedSteps,
            changeLog = (current.changeLog + summaryNote).takeLast(10),
            updatedAt = Instant.now().toString()
        )
        storage.savePath(updated)
        return LearningPathResponse(updated, computeProgress(updated))
    }

    fun saveGeneratedSubTopics(
        profileId: String,
        stepId: String,
        generated: List<SubTopicLesson>,
        parentTopicId: String? = null
    ): LearningPathResponse {
        val current = generateOrGetPath(profileId).path
        if (generated.isEmpty()) {
            return LearningPathResponse(current, computeProgress(current))
        }

        val targetStep = current.steps.firstOrNull { it.id == stepId }
            ?: throw IllegalArgumentException("Step not found: $stepId")
        val attachAsChildren = parentTopicId != null && targetStep.coreTopics.any { it.id == parentTopicId }

        val count = generated.size
        val prefix = if (attachAsChildren) "${parentTopicId}." else "t"
        val normalized = generated.mapIndexed { idx, lesson ->
            val assignedId = lesson.id.takeIf { it.isNotBlank() } ?: "$prefix${idx + 1}"
            val assignedDeps = lesson.dependsOn.takeIf { it.isNotEmpty() } ?: when {
                idx == 0 -> emptyList()
                count >= 4 && (idx == 1 || idx == 2) -> listOf("${prefix}1")
                count >= 4 && idx == 3 -> listOf("${prefix}2", "${prefix}3")
                count == 3 && (idx == 1 || idx == 2) -> listOf("${prefix}1")
                else -> listOf("$prefix$idx")
            }
            lesson.copy(id = assignedId, dependsOn = assignedDeps)
        }

        val targetName = targetStep.skillName
        val updatedSteps = current.steps.map { step ->
            if (step.id == stepId) {
                if (attachAsChildren) {
                    val updatedTopics = step.coreTopics.map { topic ->
                        if (topic.id == parentTopicId) topic.copy(children = normalized) else topic
                    }
                    step.copy(coreTopics = updatedTopics)
                } else {
                    val validTitles = normalized.map { it.title }.toSet()
                    step.copy(
                        coreTopics = normalized,
                        completedSubTopics = step.completedSubTopics.filter { it in validTitles }
                    )
                }
            } else {
                step
            }
        }

        val note = "Saved ${normalized.size} AI sub-task(s) for '$targetName'."
        val updated = current.copy(
            steps = updatedSteps,
            changeLog = (current.changeLog + note).takeLast(10),
            updatedAt = Instant.now().toString()
        )
        storage.savePath(updated)
        return LearningPathResponse(updated, computeProgress(updated))
    }

    private fun computeGaps(profile: UserProfile): GapAnalysisResult {
        val knownIds = profile.currentSkills.mapNotNull { it.skillId }.toSet()
        val knownNamesLower = profile.currentSkills.map { it.name.trim().lowercase() }.toSet()
        val excludedSet = profile.excludedGapKeys.toSet()

        val gapSkills = mutableListOf<GapSkill>()
        val seenKeys = mutableSetOf<String>()

        fun addGraphSkillIfMissing(node: SkillNode, reason: String) {
            val key = "id:${node.id}"
            if (node.id in knownIds || node.name.lowercase() in knownNamesLower) return
            if (!seenKeys.add(key)) return
            val parentName = node.parentId?.let { skillGraph.findById(it)?.name }
            val (similarity, simReason) = computeSimilarity(node, profile.currentSkills)
            gapSkills.add(
                GapSkill(
                    key = key,
                    skillId = node.id,
                    name = node.name,
                    parentId = node.parentId,
                    parentName = parentName,
                    reason = reason,
                    similarityScore = similarity,
                    similarityReason = simReason,
                    isCustom = false,
                    excluded = key in excludedSet
                )
            )
        }

        // Traverse ancestors first so prerequisites appear naturally before target skills
        for (targetId in profile.goal.targetSkillIds) {
            val targetNode = skillGraph.findById(targetId) ?: continue
            val ancestors = skillGraph.ancestorsOf(targetId)
            for (ancestor in ancestors) {
                addGraphSkillIfMissing(
                    ancestor,
                    "Prerequisite for ${targetNode.name}"
                )
            }
            addGraphSkillIfMissing(
                targetNode,
                "Required for goal '${profile.goal.title}'"
            )
        }

        // Goal custom skills + manually added gap skills
        val combinedCustom = (profile.goal.customSkills + profile.addedGapSkills)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

        for (customName in combinedCustom) {
            val matchedNode = skillGraph.findByName(customName)
            if (matchedNode != null) {
                skillGraph.ancestorsOf(matchedNode.id).forEach { ancestor ->
                    addGraphSkillIfMissing(ancestor, "Prerequisite for ${matchedNode.name}")
                }
                addGraphSkillIfMissing(matchedNode, "Added to gap analysis")
            } else {
                val key = "custom:${customName.lowercase()}"
                if (customName.lowercase() in knownNamesLower) continue
                if (!seenKeys.add(key)) continue
                val (similarity, simReason) = computeSimilarity(null, profile.currentSkills)
                gapSkills.add(
                    GapSkill(
                        key = key,
                        skillId = null,
                        name = customName,
                        parentId = null,
                        parentName = null,
                        reason = "Custom skill for goal '${profile.goal.title}'",
                        similarityScore = similarity,
                        similarityReason = simReason,
                        isCustom = true,
                        excluded = key in excludedSet
                    )
                )
            }
        }

        val bridges = computeBridgeRecommendations(profile, gapSkills)

        return GapAnalysisResult(
            profileId = profile.id,
            goalTitle = profile.goal.title,
            goalType = profile.goal.type,
            knownSkills = profile.currentSkills.map { "${it.name} (${it.level.name.lowercase()})" },
            missingSkills = gapSkills,
            bridgeRecommendations = bridges,
            excludedGapKeys = profile.excludedGapKeys,
            addedGapSkills = profile.addedGapSkills
        )
    }

    private fun computeBridgeRecommendations(
        profile: UserProfile,
        gapSkills: List<GapSkill>
    ): List<BridgeRecommendation> {
        val knownNames = profile.currentSkills.map { it.name.lowercase() }.toSet()
        val gapNames = gapSkills.map { it.name.lowercase() }.toSet()
        val targetNames = profile.goal.targetSkillIds
            .mapNotNull { skillGraph.findById(it)?.name?.lowercase() }
            .toSet()
        val alreadyCovered = knownNames + gapNames

        data class BridgeRule(
            val whenKnownAny: Set<String>,
            val whenTargetAny: Set<String>,
            val recommend: String,
            val fromLabel: String,
            val reason: String
        )

        val rules = listOf(
            BridgeRule(
                whenKnownAny = setOf("c#", ".net", ".net core"),
                whenTargetAny = setOf("kotlin", "java", "spring boot"),
                recommend = "Gradle",
                fromLabel = ".NET / MSBuild",
                reason = "Moving from .NET to JVM/Kotlin requires Gradle for builds & dependencies."
            ),
            BridgeRule(
                whenKnownAny = setOf("c#", ".net", ".net core"),
                whenTargetAny = setOf("kotlin"),
                recommend = "Ktor / Coroutines",
                fromLabel = "ASP.NET Core / Task async",
                reason = "Replaces ASP.NET Core & Task<T> when building Kotlin backends."
            ),
            BridgeRule(
                whenKnownAny = setOf("java", "spring boot"),
                whenTargetAny = setOf("c#", ".net", ".net core"),
                recommend = "LINQ & NuGet",
                fromLabel = "Java Streams / Maven",
                reason = "Core .NET equivalents to Java Streams & Maven/Gradle."
            ),
            BridgeRule(
                whenKnownAny = setOf("javascript", "react.js", "node.js"),
                whenTargetAny = setOf("python", "fastapi", "django", "flask"),
                recommend = "Virtualenv & Pytest",
                fromLabel = "npm / Jest",
                reason = "Python environment & testing counterparts to npm and Jest."
            ),
            BridgeRule(
                whenKnownAny = setOf("python", "django", "flask"),
                whenTargetAny = setOf("node.js", "next.js", "typescript"),
                recommend = "TypeScript",
                fromLabel = "Python type hints",
                reason = "Adds compile-time safety when moving from Python to Node.js."
            ),
            BridgeRule(
                whenKnownAny = setOf("mysql", "mssql", "sqlite", "sql"),
                whenTargetAny = setOf("docker", "kubernetes", "aws", "devops"),
                recommend = "CI/CD Pipelines",
                fromLabel = "Manual deploys",
                reason = "Automates testing and container builds for cloud targets."
            )
        )

        return rules.mapNotNull { rule ->
            val hasKnown = knownNames.any { it in rule.whenKnownAny }
            val hasTarget = targetNames.any { it in rule.whenTargetAny } ||
                gapNames.any { it in rule.whenTargetAny }
            if (hasKnown && hasTarget && rule.recommend.lowercase() !in alreadyCovered) {
                BridgeRecommendation(
                    skillName = rule.recommend,
                    replacesOrFrom = rule.fromLabel,
                    reason = rule.reason
                )
            } else {
                null
            }
        }
    }

    private fun buildLearningPath(
        profile: UserProfile,
        previousPath: LearningPath?,
        changeNote: String
    ): LearningPath {
        val gapResult = computeGaps(profile)
        val activeGaps = gapResult.missingSkills.filter { !it.excluded }

        // Topological sort: graph nodes ordered by depth (roots first), then custom skills
        val sortedGaps = activeGaps.sortedWith(
            compareBy<GapSkill>(
                { it.isCustom },
                { it.skillId?.let { id -> skillGraph.ancestorsOf(id).size } ?: 99 },
                { it.name.lowercase() }
            )
        )

        val previousStepByKey = previousPath?.steps?.associateBy { step ->
            step.skillId?.let { "id:$it" } ?: "custom:${step.skillName.lowercase()}"
        } ?: emptyMap()

        val steps = sortedGaps.mapIndexed { index, gap ->
            val prereqs = gap.skillId?.let { id ->
                skillGraph.ancestorsOf(id).map { it.name }
            } ?: emptyList()
            val isFoundation = gap.parentId == null && !gap.isCustom
            val previous = previousStepByKey[gap.key]
            val meta = skillGraph.metadataFor(gap.skillId)
            LearningStep(
                id = toSafeStepId(gap.key),
                order = index + 1,
                skillId = gap.skillId,
                parentId = gap.parentId,
                skillName = gap.name,
                category = meta?.category ?: "custom",
                prerequisiteNames = prereqs,
                targetLevel = if (isFoundation) SkillLevel.INTERMEDIATE else SkillLevel.ADVANCED,
                estimatedHours = if (isFoundation) 12 else 8,
                similarityScore = gap.similarityScore,
                similarityReason = gap.similarityReason,
                milestoneNote = "Readiness ${(gap.similarityScore * 100).toInt()}% — ${gap.similarityReason}",
                status = previous?.status ?: StepStatus.PENDING,
                coreTopics = previous?.coreTopics?.takeIf { it.isNotEmpty() } ?: meta?.coreTopics ?: emptyList(),
                completedSubTopics = previous?.completedSubTopics ?: emptyList(),
                isCustom = gap.isCustom
            )
        }

        val previousLog = previousPath?.changeLog ?: emptyList()
        return LearningPath(
            profileId = profile.id,
            goalTitle = profile.goal.title,
            steps = steps,
            changeLog = (previousLog + changeNote).takeLast(10),
            updatedAt = Instant.now().toString()
        )
    }

    private fun toSafeStepId(key: String): String =
        key.replace(":", "-")
            .replace(Regex("[^a-zA-Z0-9_-]+"), "-")
            .trim('-')

    private fun computeProgress(path: LearningPath): ProgressSummary {
        val total = path.steps.size
        val completed = path.steps.count { it.status == StepStatus.DONE }
        val skipped = path.steps.count { it.status == StepStatus.SKIPPED }
        val remaining = path.steps.count { it.status == StepStatus.PENDING || it.status == StepStatus.IN_PROGRESS }
        val effectiveTotal = (total - skipped).coerceAtLeast(0)
        val percent = if (effectiveTotal == 0) 100 else ((completed * 100) / effectiveTotal).coerceIn(0, 100)
        val nextStep = path.steps.firstOrNull { it.status == StepStatus.IN_PROGRESS }
            ?: path.steps.firstOrNull { it.status == StepStatus.PENDING }
        val isCompleted = total > 0 && remaining == 0

        val impactNote = buildString {
            append(path.changeLog.lastOrNull() ?: "Path ready.")
            if (isCompleted) {
                append(" All active steps are complete!")
            } else if (nextStep != null) {
                append(" Next up: Step ${nextStep.order} (${nextStep.skillName}).")
            }
        }

        return ProgressSummary(
            profileId = path.profileId,
            totalSteps = total,
            completedSteps = completed,
            skippedSteps = skipped,
            remainingSteps = remaining,
            completionPercent = percent,
            nextStep = nextStep,
            isCompleted = isCompleted,
            changeImpactNote = impactNote
        )
    }

    private fun computeSimilarity(node: SkillNode?, currentSkills: List<UserSkill>): Pair<Double, String> {
        if (currentSkills.isEmpty()) {
            return 0.10 to "No prior skills recorded yet"
        }

        if (node == null) {
            val score = if (currentSkills.size >= 2) 0.25 else 0.15
            return score to "Transferable baseline from ${currentSkills.size} existing skill(s)"
        }

        val levelBonus = { skill: UserSkill ->
            when (skill.level) {
                SkillLevel.BEGINNER -> 0.05
                SkillLevel.INTERMEDIATE -> 0.12
                SkillLevel.ADVANCED -> 0.20
            }
        }

        val knownById = currentSkills.mapNotNull { s -> s.skillId?.let { it to s } }.toMap()

        var bestScore = 0.0
        var bestReason = ""

        fun consider(score: Double, reason: String) {
            val clamped = round2(score.coerceIn(0.0, 0.95))
            if (clamped > bestScore) {
                bestScore = clamped
                bestReason = reason
            }
        }

        // 1. Graph proximity (direct parent, child, sibling, transitive ancestor)
        node.parentId?.let { parentId ->
            knownById[parentId]?.let { parentSkill ->
                consider(0.65 + levelBonus(parentSkill), "Strong match: knows parent ${parentSkill.name} (${parentSkill.level.name.lowercase()})")
            }
        }
        skillGraph.childrenOf(node.id).firstNotNullOfOrNull { child -> knownById[child.id] }?.let { childSkill ->
            consider(0.70 + levelBonus(childSkill), "Strong match: already uses child skill ${childSkill.name}")
        }
        if (node.parentId != null) {
            skillGraph.childrenOf(node.parentId).firstNotNullOfOrNull { sibling ->
                if (sibling.id != node.id) knownById[sibling.id] else null
            }?.let { siblingSkill ->
                consider(0.55 + levelBonus(siblingSkill), "Related sibling: knows ${siblingSkill.name}")
            }
        }
        val ancestorIds = skillGraph.ancestorsOf(node.id).map { it.id }.toSet()
        knownById.entries.firstOrNull { it.key in ancestorIds }?.value?.let { ancestorSkill ->
            consider(0.45 + levelBonus(ancestorSkill), "Foundational ancestor: knows ${ancestorSkill.name}")
        }

        // 2. Universal concept-tag Jaccard similarity across branches (e.g. Java <-> C#)
        val targetTags = skillGraph.conceptTagsFor(node.id)
        if (targetTags.isNotEmpty()) {
            for (known in currentSkills) {
                val knownTags = skillGraph.conceptTagsFor(known.skillId)
                if (knownTags.isEmpty()) continue
                val intersection = targetTags.intersect(knownTags)
                if (intersection.isEmpty()) continue
                val unionSize = targetTags.union(knownTags).size
                val jaccard = intersection.size.toDouble() / unionSize.toDouble()
                val conceptScore = (jaccard * 0.75) + levelBonus(known)
                val sharedSample = intersection.take(3).joinToString(", ")
                consider(conceptScore, "Concept overlap with ${known.name} ($sharedSample)")
            }
        }

        if (bestScore > 0.0) {
            return bestScore to bestReason
        }

        val baseline = if (currentSkills.size >= 3) 0.25 else 0.15
        return baseline to "New domain relative to current profile"
    }

    private fun round2(value: Double): Double = kotlin.math.round(value * 100.0) / 100.0
}
