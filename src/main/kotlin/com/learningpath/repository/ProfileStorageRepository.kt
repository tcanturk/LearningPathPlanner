package com.learningpath.repository

import com.learningpath.model.LearningPath
import com.learningpath.model.UserProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

@Serializable
private data class PersistedStore(
    val profiles: List<UserProfile> = emptyList(),
    val paths: List<LearningPath> = emptyList()
)

class ProfileStorageRepository(
    private val storageFile: File? = File("data/store.json"),
    private val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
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
        persistToDisk()
        profile
    }

    fun deleteProfile(id: String): Boolean = lock.write {
        val removed = profiles.remove(id) != null
        paths.remove(id)
        if (removed) persistToDisk()
        removed
    }

    fun getPath(profileId: String): LearningPath? = lock.read {
        paths[profileId]
    }

    fun savePath(path: LearningPath): LearningPath = lock.write {
        paths[path.profileId] = path
        persistToDisk()
        path
    }

    private fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.exists()) return
        runCatching {
            val data = json.decodeFromString<PersistedStore>(file.readText())
            data.profiles.forEach { profiles[it.id] = it }
            data.paths.forEach { paths[it.profileId] = it }
        }
    }

    private fun persistToDisk() {
        val file = storageFile ?: return
        file.parentFile?.mkdirs()
        val payload = PersistedStore(
            profiles = profiles.values.toList(),
            paths = paths.values.toList()
        )
        file.writeText(json.encodeToString(payload))
    }
}
