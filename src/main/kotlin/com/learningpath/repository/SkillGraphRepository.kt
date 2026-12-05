package com.learningpath.repository

import com.learningpath.model.SkillGraphNodeDto
import com.learningpath.model.SkillMetadataEntry
import com.learningpath.model.SkillNode
import kotlinx.serialization.json.Json
import java.io.File

class SkillGraphRepository(
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    val allSkills: List<SkillNode>
    private val byId: Map<Int, SkillNode>
    private val byNameLower: Map<String, SkillNode>
    private val childrenByParent: Map<Int?, List<SkillNode>>
    private val metadataById: Map<Int, SkillMetadataEntry>

    init {
        val raw = this::class.java.getResourceAsStream("/skills.json")?.bufferedReader()?.readText()
            ?: File("skills.json").takeIf { it.exists() }?.readText()
            ?: error("skills.json not found on classpath or working directory")

        allSkills = json.decodeFromString<List<SkillNode>>(raw)
        byId = allSkills.associateBy { it.id }
        byNameLower = allSkills.associateBy { it.name.trim().lowercase() }
        childrenByParent = allSkills.groupBy { it.parentId }

        val rawMeta = this::class.java.getResourceAsStream("/skill_metadata.json")?.bufferedReader()?.readText()
        metadataById = if (rawMeta != null) {
            json.decodeFromString<List<SkillMetadataEntry>>(rawMeta).associateBy { it.skillId }
        } else {
            emptyMap()
        }
    }

    fun metadataFor(skillId: Int?): SkillMetadataEntry? {
        if (skillId == null) return null
        metadataById[skillId]?.let { return it }
        // Inherit metadata from nearest ancestor if child has no explicit entry
        return ancestorsOf(skillId).asReversed().firstNotNullOfOrNull { metadataById[it.id] }
    }

    fun conceptTagsFor(skillId: Int?): Set<String> {
        if (skillId == null) return emptySet()
        val ownName = byId[skillId]?.name?.lowercase()
        val tags = metadataFor(skillId)?.conceptTags?.map { it.lowercase() }?.toMutableSet() ?: mutableSetOf()
        if (ownName != null) tags.add(ownName)
        return tags
    }

    fun findById(id: Int): SkillNode? = byId[id]

    fun findByName(name: String): SkillNode? = byNameLower[name.trim().lowercase()]

    fun childrenOf(skillId: Int): List<SkillNode> = childrenByParent[skillId].orEmpty()

    /**
     * Returns ancestors from top-most root down to immediate parent (excluding [skillId] itself).
     */
    fun ancestorsOf(skillId: Int): List<SkillNode> {
        val result = mutableListOf<SkillNode>()
        val visited = mutableSetOf(skillId)
        var current = byId[skillId]?.parentId
        while (current != null && visited.add(current)) {
            val parent = byId[current] ?: break
            result.add(parent)
            current = parent.parentId
        }
        return result.reversed()
    }

    fun toGraphDtos(): List<SkillGraphNodeDto> = allSkills.map { node ->
        SkillGraphNodeDto(
            id = node.id,
            name = node.name,
            parentId = node.parentId,
            parentName = node.parentId?.let { byId[it]?.name },
            category = metadataFor(node.id)?.category ?: "general",
            childrenCount = childrenByParent[node.id]?.size ?: 0
        )
    }
}
