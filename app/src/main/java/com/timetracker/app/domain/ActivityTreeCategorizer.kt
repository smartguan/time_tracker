package com.timetracker.app.domain

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.logging.NoOpLogger
import com.timetracker.app.logging.TelemetryLogger
import java.util.Locale

data class CategorizationOutcome(
    val parentNode: ActivityNodeEntity,
    val leafNode: ActivityNodeEntity,
    val matchType: MatchType
)

enum class MatchType {
    EXACT_OR_ALIAS_MATCH,
    SEMANTIC_MERGED_NODE,
    NEW_LEAF_UNDER_EXISTING_PARENT,
    NEW_BRANCH_AND_LEAF
}

/**
 * Categorizes user activities into a dynamic hierarchical tree:
 * - Merges semantically equivalent phrases onto the same node (e.g., "feeding baby" == "baby eating")
 * - Groups related activities under a parent branch (e.g., "feeding baby" & "cuddling baby to sleep" -> "Baby Sitting")
 * - Dynamically grows new branches and nodes as the user logs unseen activities.
 */
class ActivityTreeCategorizer(
    private val dao: TimeTrackerDao,
    private val logger: TelemetryLogger = NoOpLogger
) {
    private val stopWords = setOf(
        "the", "a", "an", "to", "for", "with", "my", "our", "in", "on", "of", "and", "at", "some", "time"
    )

    // Lightweight canonical synonym map so different wordings collapse to the same semantic concepts
    private val conceptSynonyms: Map<String, String> = mapOf(
        // Feeding / eating
        "feed" to "feed", "feeding" to "feed", "fed" to "feed",
        "eat" to "feed", "eating" to "feed", "ate" to "feed",
        "nurse" to "feed", "nursing" to "feed", "breastfeed" to "feed", "breastfeeding" to "feed",
        "bottle" to "feed", "formula" to "feed", "milk" to "feed",
        // Baby / infant
        "baby" to "baby", "infant" to "baby", "newborn" to "baby", "toddler" to "baby", "kid" to "baby",
        // Cuddling / soothing / sleeping
        "cuddle" to "cuddle", "cuddling" to "cuddle", "cuddled" to "cuddle",
        "rock" to "cuddle", "rocking" to "cuddle", "soothe" to "cuddle", "soothing" to "cuddle",
        "hold" to "cuddle", "holding" to "cuddle",
        "sleep" to "sleep", "sleeping" to "sleep", "nap" to "sleep", "napping" to "sleep", "bedtime" to "sleep",
        // Diaper
        "diaper" to "diaper", "diapers" to "diaper", "changing" to "change", "change" to "change",
        // Work
        "code" to "code", "coding" to "code", "programming" to "code", "developing" to "code", "dev" to "code",
        "meeting" to "meeting", "meetings" to "meeting", "call" to "meeting", "sync" to "meeting", "standup" to "meeting",
        "email" to "email", "emails" to "email", "inbox" to "email", "slack" to "email",
        // Exercise
        "run" to "run", "running" to "run", "jog" to "run", "jogging" to "run",
        "walk" to "walk", "walking" to "walk", "stroll" to "walk",
        "workout" to "workout", "exercise" to "workout", "exercising" to "workout", "gym" to "workout", "lifting" to "workout",
        // Household
        "cook" to "cook", "cooking" to "cook", "dinner" to "cook", "lunch" to "cook", "breakfast" to "cook", "meal" to "cook",
        "clean" to "clean", "cleaning" to "clean", "dishes" to "clean", "laundry" to "clean", "tidy" to "clean",
        // Learning
        "read" to "read", "reading" to "read", "book" to "read",
        "study" to "study", "studying" to "study", "course" to "study", "learning" to "study"
    )

    private data class BranchSeed(
        val name: String,
        val colorHex: Long,
        val keywords: Set<String>
    )

    private val knownBranches = listOf(
        BranchSeed(
            name = "Baby Sitting",
            colorHex = 0xFFEC4899,
            keywords = setOf("baby", "diaper", "stroller", "tummy", "pacifier", "crib", "burp", "burping", "cuddle")
        ),
        BranchSeed(
            name = "Work",
            colorHex = 0xFF3B82F6,
            keywords = setOf("code", "meeting", "email", "work", "project", "review", "design", "bug", "deploy", "planning", "interview")
        ),
        BranchSeed(
            name = "Health & Fitness",
            colorHex = 0xFF10B981,
            keywords = setOf("run", "walk", "workout", "yoga", "stretch", "meditate", "meditation", "swim", "bike", "cycling", "doctor")
        ),
        BranchSeed(
            name = "Household",
            colorHex = 0xFFF59E0B,
            keywords = setOf("cook", "clean", "grocery", "groceries", "shopping", "chore", "chores", "trash", "repair", "garden")
        ),
        BranchSeed(
            name = "Learning",
            colorHex = 0xFF8B5CF6,
            keywords = setOf("read", "study", "podcast", "lecture", "practice", "research", "tutorial", "writing")
        ),
        BranchSeed(
            name = "Rest & Leisure",
            colorHex = 0xFF06B6D4,
            keywords = setOf("sleep", "movie", "game", "gaming", "tv", "music", "friends", "family", "relax", "relaxing")
        )
    )

    private val dynamicPalette = listOf(
        0xFF6366F1, 0xFF14B8A6, 0xFFF97316, 0xFFA855F7, 0xFFEF4444, 0xFF0EA5E9, 0xFF84CC16
    )

    suspend fun categorizeAndPersist(activityPhrase: String): CategorizationOutcome {
        val normalizedPhrase = normalizePhrase(activityPhrase)
        val inputConcepts = extractConcepts(activityPhrase)
        val existingNodes = dao.getAllNodes()
        val roots = existingNodes.filter { it.parentId == null }
        val leaves = existingNodes.filter { it.parentId != null }

        // 1. Check exact / alias match on existing leaf nodes
        for (leaf in leaves) {
            val aliases = parseAliases(leaf.aliases) + normalizePhrase(leaf.canonicalName)
            if (normalizedPhrase in aliases) {
                val parent = roots.firstOrNull { it.id == leaf.parentId } ?: leaf
                logger.trace("TreeMatcher", "Exact/alias match", mapOf("input" to activityPhrase, "node" to leaf.canonicalName))
                return CategorizationOutcome(parent, leaf, MatchType.EXACT_OR_ALIAS_MATCH)
            }
        }

        // 2. Semantic match on existing leaf nodes (e.g., "baby eating" -> "Feeding Baby")
        var bestLeaf: ActivityNodeEntity? = null
        var bestScore = 0.0
        for (leaf in leaves) {
            val candidatePhrases = listOf(leaf.canonicalName) + parseAliases(leaf.aliases)
            val maxSim = candidatePhrases.maxOf { jaccardSimilarity(inputConcepts, extractConcepts(it)) }
            if (maxSim > bestScore) {
                bestScore = maxSim
                bestLeaf = leaf
            }
        }

        if (bestLeaf != null && bestScore >= 0.65) {
            val updatedAliases = (parseAliases(bestLeaf.aliases) + normalizedPhrase)
                .distinct()
                .joinToString(",")
            val updatedLeaf = bestLeaf.copy(aliases = updatedAliases)
            dao.updateNode(updatedLeaf)
            val parent = roots.firstOrNull { it.id == updatedLeaf.parentId } ?: updatedLeaf
            logger.info(
                "TreeMatcher",
                "Merged activity phrase into existing semantic node",
                mapOf("input" to activityPhrase, "mergedInto" to updatedLeaf.canonicalName, "score" to bestScore)
            )
            return CategorizationOutcome(parent, updatedLeaf, MatchType.SEMANTIC_MERGED_NODE)
        }

        // 3. Determine best parent branch (existing root or dynamically grown root)
        val matchedSeed = inferBranchSeed(inputConcepts)
        val existingParent = if (matchedSeed != null) {
            roots.firstOrNull { it.canonicalName.equals(matchedSeed.name, ignoreCase = true) }
        } else {
            // Check if any existing root shares a concept with the input
            roots.maxByOrNull { jaccardSimilarity(inputConcepts, extractConcepts(it.canonicalName)) }
                ?.takeIf { jaccardSimilarity(inputConcepts, extractConcepts(it.canonicalName)) >= 0.4 }
        }

        val leafDisplayName = toTitleCase(activityPhrase)

        if (existingParent != null) {
            val newLeafId = dao.insertNode(
                ActivityNodeEntity(
                    parentId = existingParent.id,
                    canonicalName = leafDisplayName,
                    aliases = normalizedPhrase,
                    colorHex = existingParent.colorHex
                )
            )
            val newLeaf = ActivityNodeEntity(
                id = newLeafId,
                parentId = existingParent.id,
                canonicalName = leafDisplayName,
                aliases = normalizedPhrase,
                colorHex = existingParent.colorHex
            )
            logger.info(
                "TreeMatcher",
                "Created new leaf under existing parent branch",
                mapOf("parent" to existingParent.canonicalName, "leaf" to leafDisplayName)
            )
            return CategorizationOutcome(existingParent, newLeaf, MatchType.NEW_LEAF_UNDER_EXISTING_PARENT)
        }

        // 4. Dynamically grow a brand-new parent branch + leaf node
        val newBranchName = matchedSeed?.name ?: inferDynamicRootName(activityPhrase, inputConcepts)
        val branchColor = matchedSeed?.colorHex ?: dynamicPalette[roots.size % dynamicPalette.size]
        val newParentId = dao.insertNode(
            ActivityNodeEntity(
                parentId = null,
                canonicalName = newBranchName,
                aliases = normalizePhrase(newBranchName),
                colorHex = branchColor
            )
        )
        val newParent = ActivityNodeEntity(
            id = newParentId,
            parentId = null,
            canonicalName = newBranchName,
            aliases = normalizePhrase(newBranchName),
            colorHex = branchColor
        )
        val newLeafId = dao.insertNode(
            ActivityNodeEntity(
                parentId = newParentId,
                canonicalName = leafDisplayName,
                aliases = normalizedPhrase,
                colorHex = branchColor
            )
        )
        val newLeaf = ActivityNodeEntity(
            id = newLeafId,
            parentId = newParentId,
            canonicalName = leafDisplayName,
            aliases = normalizedPhrase,
            colorHex = branchColor
        )
        logger.info(
            "TreeMatcher",
            "Dynamically grew new tree branch and leaf",
            mapOf("branch" to newBranchName, "leaf" to leafDisplayName)
        )
        return CategorizationOutcome(newParent, newLeaf, MatchType.NEW_BRANCH_AND_LEAF)
    }

    fun semanticPhraseSimilarity(phraseA: String, phraseB: String): Double {
        return jaccardSimilarity(extractConcepts(phraseA), extractConcepts(phraseB))
    }

    internal fun extractConcepts(phrase: String): Set<String> {
        val tokens = normalizePhrase(phrase)
            .split(" ")
            .filter { it.isNotBlank() && it !in stopWords }
        return tokens.map { token ->
            conceptSynonyms[token] ?: simpleStem(token)
        }.toSet()
    }

    private fun inferBranchSeed(concepts: Set<String>): BranchSeed? {
        // Prioritize Baby Sitting if "baby" is present even when paired with "sleep" or "feed"
        if ("baby" in concepts) {
            return knownBranches.first { it.name == "Baby Sitting" }
        }
        return knownBranches
            .map { seed -> seed to concepts.intersect(seed.keywords).size }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun inferDynamicRootName(rawPhrase: String, concepts: Set<String>): String {
        val primary = concepts.lastOrNull() ?: normalizePhrase(rawPhrase).split(" ").firstOrNull() ?: "General"
        return toTitleCase(primary)
    }

    private fun jaccardSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val intersection = a.intersect(b).size.toDouble()
        val union = a.union(b).size.toDouble()
        return intersection / union
    }

    private fun simpleStem(word: String): String {
        return when {
            word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
            word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
            word.length > 4 && word.endsWith("es") -> word.dropLast(2)
            word.length > 3 && word.endsWith("s") -> word.dropLast(1)
            else -> word
        }
    }

    private fun normalizePhrase(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun parseAliases(aliases: String): Set<String> =
        aliases.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()

    private fun toTitleCase(text: String): String =
        text.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                }
            }
}
