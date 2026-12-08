package com.learningpath.repository

import com.learningpath.model.LearningGoal
import com.learningpath.model.LearningPath
import com.learningpath.model.UserProfile
import com.learningpath.model.UserSkill
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Per-user JSON document stored in `data/users/<id>.json`.
 * Fields are ordered so known skills (`currentSkills`) appear before `goal` and `learningPath`.
 */
@Serializable
private data class UserFileDocument(
    val id: String,
    val name: String,
    val experienceSummary: String = "",
    val updatedAt: String,
    val currentSkills: List<UserSkill> = emptyList(),
    val goal: LearningGoal,
    val excludedGapKeys: List<String> = emptyList(),
    val addedGapSkills: List<String> = emptyList(),
    val learningPath: LearningPath? = null
)

@Serializable
private data class LegacyPersistedStore(
    val profiles: List<UserProfile> = emptyList(),
    val paths: List<LearningPath> = emptyList()
)

class ProfileStorageRepository(
    private val storageFile: File? = File("data/users"),
    private val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    private val lock = ReentrantReadWriteLock()
    private val profiles = ConcurrentHashMap<String, UserProfile>()
    private val paths = ConcurrentHashMap<String, LearningPath>()

    init {
        loadFromDisk()
    }

    fun listProfiles(): List<UserProfile> = lock.read {
        profiles.values.sortedByDescending { it.updatedAt }
    }

    fun getProfile(id: String): UserProfile? = lock.read {
        profiles[id]
    }

    fun saveProfile(profile: UserProfile): UserProfile = lock.write {
        profiles[profile.id] = profile
        persistUser(profile.id)
        profile
    }

    fun deleteProfile(id: String): Boolean = lock.write {
        val removed = profiles.remove(id) != null
        paths.remove(id)
        if (removed) {
            userFileFor(id)?.takeIf { it.exists() }?.delete()
        }
        removed
    }

    fun getPath(profileId: String): LearningPath? = lock.read {
        paths[profileId]
    }

    fun savePath(path: LearningPath): LearningPath = lock.write {
        paths[path.profileId] = path
        persistUser(path.profileId)
        path
    }

    private fun userFileFor(profileId: String): File? {
        val dir = storageFile ?: return null
        val safeId = profileId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(dir, "$safeId.json")
    }

    private fun loadFromDisk() {
        val dir = storageFile ?: return
        if (dir.isDirectory) {
            dir.listFiles { f -> f.isFile && f.extension == "json" }?.forEach { file ->
                runCatching {
                    val doc = json.decodeFromString<UserFileDocument>(file.readText())
                    profiles[doc.id] = UserProfile(
                        id = doc.id,
                        name = doc.name,
                        experienceSummary = doc.experienceSummary,
                        currentSkills = doc.currentSkills,
                        goal = doc.goal,
                        excludedGapKeys = doc.excludedGapKeys,
                        addedGapSkills = doc.addedGapSkills,
                        updatedAt = doc.updatedAt
                    )
                    doc.learningPath?.let { paths[doc.id] = it }
                }
            }
        }

        // One-time migration from legacy single data/store.json if present
        val legacyFile = File(dir.parentFile ?: File("."), "store.json")
        if (profiles.isEmpty() && legacyFile.isFile) {
            runCatching {
                val legacy = json.decodeFromString<LegacyPersistedStore>(legacyFile.readText())
                val pathMap = legacy.paths.associateBy { it.profileId }
                legacy.profiles.forEach { profile ->
                    profiles[profile.id] = profile
                    pathMap[profile.id]?.let { paths[profile.id] = it }
                    persistUser(profile.id)
                }
            }
        }
    }

    private fun persistUser(profileId: String) {
        val profile = profiles[profileId] ?: return
        val dir = storageFile ?: return
        dir.mkdirs()
        val target = userFileFor(profileId) ?: return
        val doc = UserFileDocument(
            id = profile.id,
            name = profile.name,
            experienceSummary = profile.experienceSummary,
            updatedAt = profile.updatedAt,
            currentSkills = profile.currentSkills,
            goal = profile.goal,
            excludedGapKeys = profile.excludedGapKeys,
            addedGapSkills = profile.addedGapSkills,
            learningPath = paths[profileId]
        )
        target.writeText(json.encodeToString(doc) + "\n")
    }
}
