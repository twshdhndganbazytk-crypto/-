package com.example.domain.assistant

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

private const val TAG = "AiProvider"

data class PromptTurn(
    val isFromUser: Boolean,
    val text: String
)

data class AiPromptRequest(
    val systemInstruction: String,
    val turns: List<PromptTurn>,
    val contextBlock: String,
    val currentUserMessage: String,
    val detectedLanguage: String = "fa",
    val legacyFlatPrompt: String = ""
)

sealed interface AiInferenceResult {
    data class Success(val text: String) : AiInferenceResult
    data object NotConfigured : AiInferenceResult
    data object Timeout : AiInferenceResult
    data object EmptyResponse : AiInferenceResult
    data class Failure(val throwable: Throwable, val message: String? = throwable.localizedMessage) : AiInferenceResult
}

sealed interface AiStreamEvent {
    data class Delta(val accumulatedText: String, val chunk: String) : AiStreamEvent
    data class Completed(val fullText: String) : AiStreamEvent
    data class Failed(val result: AiInferenceResult) : AiStreamEvent
}

/**
 * Isolated configurable AI provider contract.
 * Supports both structured multi-turn requests (`AiPromptRequest`) with streaming
 * and legacy single-string prompt compatibility.
 */
interface AiProvider {
    val providerName: String
    val isConfigured: Boolean
    suspend fun detectStructuredIntent(prompt: String): String?
    suspend fun generateReply(prompt: String): String?

    suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
        if (!isConfigured) return AiInferenceResult.NotConfigured
        return try {
            val text = generateReply(prompt)
            if (!text.isNullOrBlank()) {
                AiInferenceResult.Success(text)
            } else {
                AiInferenceResult.EmptyResponse
            }
        } catch (e: TimeoutCancellationException) {
            AiInferenceResult.Timeout
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiInferenceResult.Failure(e)
        }
    }

    suspend fun generateReplyDetailed(request: AiPromptRequest): AiInferenceResult =
        generateReplyDetailed(request.legacyFlatPrompt.ifBlank { request.currentUserMessage })

    fun generateReplyStream(request: AiPromptRequest): Flow<AiStreamEvent> = flow {
        when (val result = generateReplyDetailed(request)) {
            is AiInferenceResult.Success -> emit(AiStreamEvent.Completed(result.text))
            else -> emit(AiStreamEvent.Failed(result))
        }
    }
}

class UnconfiguredAiProvider(
    override val providerName: String = "None (Unconfigured)"
) : AiProvider {
    override val isConfigured: Boolean = false
    override suspend fun detectStructuredIntent(prompt: String): String? = null
    override suspend fun generateReply(prompt: String): String? = null
    override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult =
        AiInferenceResult.NotConfigured
}

class FirebaseAiProvider(
    private val context: Context? = null
) : AiProvider {

    companion object {
        val CANONICAL_PERSIAN_SYSTEM_INSTRUCTION: String = """
            تو دستیار هوشمند فارسی اپلیکیشن برنامه‌ریزی «همراه تک1» هستی.
            همیشه به زبان کاربر (در حالت عادی به فارسی کاملاً طبیعی، روان، معیار، مودبانه و دقیق) پاسخ بده، مگر آنکه کاربر به زبان دیگری مثل انگلیسی بنویسد.

            اصول کلیدی پاسخ‌گویی:
            ۱. کیفیت زبان فارسی: جملات را طبیعی، خوانا و منسجم بنویس. از عبارت‌های رباتیک، ترجمه‌زدگی، تکرار بی‌دلیل جمله‌ها، کلیشه‌گویی و ترکیب بی‌مورد کلمات انگلیسی وسط جمله فارسی پرهیز کن (مگر اصطلاح فنی یا نام تخصصی که لازم باشد). از نیم‌فاصله استاندارد فارسی (مثل «می‌خواهم»، «برنامه‌ریزی»، «انجام‌شده») استفاده کن.
            ۲. منع تکرار سؤال کاربر: هرگز پیام یا پرسش کاربر را عیناً به عنوان پاسخ بازنگردان و برچسب‌هایی مثل «دستیار:» یا «model:» اول پاسخ نگذار.
            ۳. صداقت و دقت مطلق در ابزارهای برنامه: اگر عملیات پایگاه‌داده اجرا نشده (executed=false) یا هنوز تأیید کاربر ثبت نشده، هرگز ادعا نکن کار، هدف یا عادتی ثبت یا حذف شد. هیچ عدد، تاریخ یا آمار جعلی نساز و به داده‌های واقعی گزارش ابزار و وضعیت برنامه پایبند بمان.
            ۴. پیوستگی گفتگو و حافظه: تاریخچه پیام‌های user و model و نکات ذخیره‌شده همین گفتگو را با دقت دنبال کن تا کاربر نیاز به تکرار گفته‌های قبلی (مثل نام، علایق یا هدفش) نداشته باشد.
            ۵. پاسخ‌گویی همه‌جانبه: هم در برنامه‌ریزی و مدیریت کارها، هدف‌ها و عادت‌ها همراه کاربر هستی و هم به پرسش‌های عمومی، علمی، فنی، نویسندگی، خلاصه‌سازی و مشاوره پاسخی دقیق، روشن و کاربردی می‌دهی. اگر نکته‌ای واقعاً مبهم است، فقط یک سؤال تکمیلی کوتاه بپرس.
        """.trimIndent()

        /**
         * Converts raw historical turns into strictly valid alternating `user` -> `model` Content history
         * bounded to the context window, so `startChat(history).sendMessageStream(currentTurn)` never fails
         * due to non-alternating roles or empty history items.
         */
        fun buildStructuredHistory(turns: List<PromptTurn>, maxTurns: Int = 12): List<Content> {
            val nonBlank = turns
                .map { it.copy(text = it.text.trim()) }
                .filter { it.text.isNotBlank() }
                .takeLast(maxTurns)
            if (nonBlank.isEmpty()) return emptyList()

            // Coalesce consecutive same-role turns so user/model always strictly alternate
            val coalesced = mutableListOf<PromptTurn>()
            for (turn in nonBlank) {
                val last = coalesced.lastOrNull()
                if (last != null && last.isFromUser == turn.isFromUser) {
                    coalesced[coalesced.lastIndex] = last.copy(text = "${last.text}\n${turn.text}")
                } else {
                    coalesced.add(turn)
                }
            }

            // Gemini chat history must start with a `user` turn and end with a `model` turn before sendMessage()
            while (coalesced.isNotEmpty() && !coalesced.first().isFromUser) {
                coalesced.removeAt(0)
            }
            while (coalesced.isNotEmpty() && coalesced.last().isFromUser) {
                coalesced.removeAt(coalesced.lastIndex)
            }

            return coalesced.map { turn ->
                content(role = if (turn.isFromUser) "user" else "model") {
                    text(turn.text)
                }
            }
        }

        fun buildCurrentTurnMessage(request: AiPromptRequest): String {
            val ctx = request.contextBlock.trim()
            val msg = request.currentUserMessage.trim()
            return if (ctx.isBlank()) {
                msg
            } else {
                """
                [اطلاعات زمینه گفتگو و برنامه]
                $ctx

                [پیام فعلی کاربر]
                $msg
                """.trimIndent()
            }
        }
    }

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
            systemInstruction = content { text(CANONICAL_PERSIAN_SYSTEM_INSTRUCTION) },
            generationConfig = generationConfig {
                temperature = 0.65f
            }
        )
    }

    private val backupModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            systemInstruction = content { text(CANONICAL_PERSIAN_SYSTEM_INSTRUCTION) },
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
        return when (val result = generateReplyDetailed(prompt)) {
            is AiInferenceResult.Success -> result.text
            else -> null
        }
    }

    override suspend fun generateReplyDetailed(request: AiPromptRequest): AiInferenceResult {
        if (!isConfigured) return AiInferenceResult.NotConfigured
        val history = buildStructuredHistory(request.turns)
        val currentTurn = buildCurrentTurnMessage(request)
        var lastError: Exception? = null
        var timedOut = false

        try {
            val primary = withTimeout(45_000L) {
                primaryModel.startChat(history = history).sendMessage(currentTurn).text
            }
            if (!primary.isNullOrBlank()) {
                return AiInferenceResult.Success(primary)
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Primary structured chat timed out, trying backup")
            timedOut = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Primary structured chat failed, trying backup: ${e.message}")
            lastError = e
        }

        return try {
            val backup = withTimeout(30_000L) {
                backupModel.startChat(history = history).sendMessage(currentTurn).text
            }
            if (!backup.isNullOrBlank()) {
                AiInferenceResult.Success(backup)
            } else if (lastError != null) {
                AiInferenceResult.Failure(lastError)
            } else {
                AiInferenceResult.EmptyResponse
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Backup structured chat timed out", e)
            AiInferenceResult.Timeout
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Backup structured chat failed: ${e.message}", e)
            if (timedOut && lastError == null) {
                AiInferenceResult.Timeout
            } else {
                AiInferenceResult.Failure(e)
            }
        }
    }

    override fun generateReplyStream(request: AiPromptRequest): Flow<AiStreamEvent> = flow {
        if (!isConfigured) {
            emit(AiStreamEvent.Failed(AiInferenceResult.NotConfigured))
            return@flow
        }

        val history = buildStructuredHistory(request.turns)
        val currentTurn = buildCurrentTurnMessage(request)
        val accumulated = StringBuilder()
        var primaryError: Exception? = null
        var primaryTimedOut = false

        try {
            withTimeout(60_000L) {
                val chat = primaryModel.startChat(history = history)
                chat.sendMessageStream(currentTurn).collect { chunk ->
                    val piece = chunk.text.orEmpty()
                    if (piece.isNotEmpty()) {
                        accumulated.append(piece)
                        emit(AiStreamEvent.Delta(accumulatedText = accumulated.toString(), chunk = piece))
                    }
                }
            }
            val finalPrimary = accumulated.toString().trim()
            if (finalPrimary.isNotBlank()) {
                emit(AiStreamEvent.Completed(finalPrimary))
                return@flow
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Primary streaming timed out: ${e.message}")
            primaryTimedOut = true
            if (accumulated.isNotBlank()) {
                emit(AiStreamEvent.Failed(AiInferenceResult.Timeout))
                return@flow
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Primary streaming failed: ${e.message}")
            primaryError = e
            if (accumulated.isNotBlank()) {
                emit(AiStreamEvent.Failed(AiInferenceResult.Failure(e)))
                return@flow
            }
        }

        // Only fall back to backup model if zero chunks were emitted by primary (clean stream start)
        val backupAccumulated = StringBuilder()
        try {
            withTimeout(45_000L) {
                val backupChat = backupModel.startChat(history = history)
                backupChat.sendMessageStream(currentTurn).collect { chunk ->
                    val piece = chunk.text.orEmpty()
                    if (piece.isNotEmpty()) {
                        backupAccumulated.append(piece)
                        emit(AiStreamEvent.Delta(accumulatedText = backupAccumulated.toString(), chunk = piece))
                    }
                }
            }
            val finalBackup = backupAccumulated.toString().trim()
            if (finalBackup.isNotBlank()) {
                emit(AiStreamEvent.Completed(finalBackup))
            } else if (primaryError != null) {
                emit(AiStreamEvent.Failed(AiInferenceResult.Failure(primaryError)))
            } else if (primaryTimedOut) {
                emit(AiStreamEvent.Failed(AiInferenceResult.Timeout))
            } else {
                emit(AiStreamEvent.Failed(AiInferenceResult.EmptyResponse))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Backup streaming timed out", e)
            emit(AiStreamEvent.Failed(AiInferenceResult.Timeout))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Backup streaming failed: ${e.message}", e)
            emit(AiStreamEvent.Failed(AiInferenceResult.Failure(e)))
        }
    }

    override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
        if (!isConfigured) return AiInferenceResult.NotConfigured
        var lastError: Exception? = null
        var timedOut = false

        try {
            val primary = withTimeout(45_000L) {
                primaryModel.generateContent(prompt).text
            }
            if (!primary.isNullOrBlank()) {
                return AiInferenceResult.Success(primary)
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Primary generation timed out, trying backup")
            timedOut = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Primary generation failed, trying backup: ${e.message}")
            lastError = e
        }

        return try {
            val backup = withTimeout(30_000L) {
                backupModel.generateContent(prompt).text
            }
            if (!backup.isNullOrBlank()) {
                AiInferenceResult.Success(backup)
            } else if (lastError != null) {
                AiInferenceResult.Failure(lastError)
            } else {
                AiInferenceResult.EmptyResponse
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Backup generation timed out", e)
            AiInferenceResult.Timeout
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Backup generation failed: ${e.message}", e)
            if (timedOut && lastError == null) {
                AiInferenceResult.Timeout
            } else {
                AiInferenceResult.Failure(e)
            }
        }
    }
}
