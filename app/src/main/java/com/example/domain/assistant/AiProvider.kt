package com.example.domain.assistant

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

private const val TAG = "AiProvider"

/**
 * Isolated configurable AI provider contract.
 * Keeps external LLM inference strictly decoupled from domain engines and persistence.
 */
interface AiProvider {
    val providerName: String
    val isConfigured: Boolean
    suspend fun detectStructuredIntent(prompt: String): String?
    suspend fun generateReply(prompt: String): String?
}

class UnconfiguredAiProvider(
    override val providerName: String = "None (Unconfigured)"
) : AiProvider {
    override val isConfigured: Boolean = false
    override suspend fun detectStructuredIntent(prompt: String): String? = null
    override suspend fun generateReply(prompt: String): String? = null
}

class FirebaseAiProvider(
    private val context: Context? = null
) : AiProvider {

    override val providerName: String = "Firebase AI Logic (Gemini)"

    override val isConfigured: Boolean
        get() = runCatching {
            if (context != null) {
                FirebaseApp.getApps(context).isNotEmpty()
            } else {
                FirebaseApp.getInstance() != null
            }
        }.getOrDefault(false)

    private val intentSchema = Schema.obj(
        properties = mapOf(
            "intentType" to Schema.string(
                description = "GREETING, QUESTION, ADVICE, PLANNING, MORNING_REVIEW, EVENING_REVIEW, WEEKLY_REVIEW, TASK_ACTION, HABIT_ACTION, GOAL_ACTION, MEMORY_ACTION, RECOMMENDATION_QUERY, or GENERAL_CHAT"
            ),
            "requiresTool" to Schema.boolean(
                description = "True when actionable planner operation is requested AND required details exist, or when querying live planner/review/recommendation data."
            ),
            "tool" to Schema.string(
                description = "CREATE_GOAL, SPLIT_GOAL, CHECK_DELAYED_GOALS, DELETE_GOAL, CREATE_TASK, EDIT_TASK, COMPLETE_TASK, DELETE_TASK, QUERY_HIGH_PRIORITY, CREATE_HABIT, CHECK_HABIT, HABIT_REPORT, DELETE_HABIT, DAILY_PLAN, WEEKLY_PLAN, LONG_TERM_PLAN, RESCHEDULE_PLAN, MORNING_REVIEW, EVENING_REVIEW, WEEKLY_REVIEW, QUERY_SUMMARY, QUERY_WEEKLY_REPORT, QUERY_UNFINISHED, SEARCH_MEMORY, SAVE_MEMORY, NONE"
            ),
            "isSensitive" to Schema.boolean(),
            "language" to Schema.string(description = "'fa' or 'en'"),
            "title" to Schema.string(),
            "newTitle" to Schema.string(),
            "description" to Schema.string(),
            "daysFromNow" to Schema.integer(),
            "time" to Schema.string(description = "HH:MM 24h"),
            "durationMinutes" to Schema.integer(),
            "availableMinutes" to Schema.integer(),
            "priority" to Schema.integer(),
            "reminder" to Schema.boolean(),
            "frequency" to Schema.string(description = "DAILY, WEEKLY, CUSTOM"),
            "targetDaysPerWeek" to Schema.integer(),
            "energyLevel" to Schema.string(description = "LOW, MEDIUM, HIGH"),
            "mainObstacle" to Schema.string(description = "TIME, ENERGY, UNEXPECTED, UNCLEAR"),
            "note" to Schema.string(),
            "memoryLevel" to Schema.string(description = "PROFILE, PREFERENCE, CONSTRAINT, GOAL_NOTE, PATTERN"),
            "memoryContent" to Schema.string(),
            "searchQuery" to Schema.string(),
            "subtasks" to Schema.array(items = Schema.string())
        ),
        optionalProperties = listOf(
            "tool", "isSensitive", "language", "title", "newTitle", "description",
            "daysFromNow", "time", "durationMinutes", "availableMinutes", "priority",
            "reminder", "frequency", "targetDaysPerWeek", "energyLevel", "mainObstacle",
            "note", "memoryLevel", "memoryContent", "searchQuery", "subtasks"
        )
    )

    private val intentModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = intentSchema
                temperature = 0.1f
            }
        )
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                temperature = 0.65f
            }
        )
    }

    private val backupModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                temperature = 0.65f
            }
        )
    }

    override suspend fun detectStructuredIntent(prompt: String): String? {
        if (!isConfigured) return null
        return try {
            withTimeout(15_000L) {
                intentModel.generateContent(prompt).text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Structured intent detection failed: ${e.message}")
            null
        }
    }

    override suspend fun generateReply(prompt: String): String? {
        if (!isConfigured) return null
        try {
            val primary = withTimeout(45_000L) {
                primaryModel.generateContent(prompt).text
            }
            if (!primary.isNullOrBlank()) return primary
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Primary generation failed, trying backup: ${e.message}")
        }

        return try {
            withTimeout(30_000L) {
                backupModel.generateContent(prompt).text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Backup generation failed: ${e.message}", e)
            null
        }
    }
}
