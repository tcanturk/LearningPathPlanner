package com.learningpath.repository

import com.learningpath.model.SkillGraphNodeDto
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

    init {
        val raw = this::class.java.getResourceAsStream("/skills.json")?.bufferedReader()?.readText()
            ?: File("skills.json").takeIf { it.exists() }?.readText()
            ?: error("skills.json not found on classpath or working directory")

        allSkills = json.decodeFromString<List<SkillNode>>(raw)
        byId = allSkills.associateBy { it.id }
        byNameLower = allSkills.associateBy { it.name.trim().lowercase() }
        childrenByParent = allSkills.groupBy { it.parentId }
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
            childrenCount = childrenByParent[node.id]?.size ?: 0
        )
    }
}
