package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.utilities.PersianTextUtils
import com.example.utilities.ServiceAvailabilityProvider
import org.json.JSONObject
import java.util.UUID

class ConversationEngine(
    val memoryManager: MemoryManager,
    val contextManager: ContextManager,
    val intentEngine: IntentDetectionEngine,
    val planningEngine: PlanningEngine,
    val taskEngine: TaskManagementEngine,
    val habitEngine: HabitEngine,
    val goalEngine: GoalManagementEngine,
    val dailyReviewEngine: DailyReviewEngine,
    val weeklyReviewEngine: WeeklyReviewEngine,
    val recommendationEngine: RecommendationEngine,
    val responseGenerator: ResponseGenerator,
    private val availabilityProvider: ServiceAvailabilityProvider? = null,
    private val personalityProvider: (() -> AssistantPersonality)? = null
) {

    suspend fun processMessage(
        userMessage: String,
        userName: String? = null,
        sessionId: Long = 1L,
        personality: AssistantPersonality = personalityProvider?.invoke() ?: AssistantPersonality.MOTIVATIONAL,
        idempotencyKey: String? = null,
        skipUserMessagePersist: Boolean = false,
        onStreamingChunk: (suspend (String) -> Unit)? = null
    ): AssistantMessageEntity {
        val cleanInput = userMessage.trim()
        if (!skipUserMessagePersist) {
            memoryManager.recordUserMessageIfPending(cleanInput, sessionId)
        }

        val effectiveIdempotencyKey = idempotencyKey ?: "msg_${sessionId}_${cleanInput.hashCode()}_${System.currentTimeMillis() / 3000L}"

        // Check if there is a pending sensitive confirmation or memory consent waiting in this session
        val pendingMsg = memoryManager.getPendingConfirmation(sessionId)
        if (pendingMsg != null) {
            if (intentEngine.isConfirmationYes(cleanInput)) {
                return resolvePendingConfirmation(
                    messageId = pendingMsg.id,
                    approved = true,
                    sessionId = sessionId,
                    recordUserReply = false
                )
            } else if (intentEngine.isConfirmationNo(cleanInput)) {
                return resolvePendingConfirmation(
                    messageId = pendingMsg.id,
                    approved = false,
                    sessionId = sessionId,
                    recordUserReply = false
                )
            }
        }

        val recent = memoryManager.getRecentMessages(sessionId, 4)
        val lastAiText = recent.lastOrNull { !it.isFromUser && !it.isError }?.text
        val isOnline = availabilityProvider?.refresh() ?: true

        // 1. Intent Detection
        val intent = intentEngine.detect(
            userMessage = cleanInput,
            lastAssistantText = lastAiText,
            allowRemoteModel = isOnline
        )

        // 2. Context Retrieval
        val context = contextManager.buildContext(
            userMessage = cleanInput,
            userName = userName,
            sessionId = sessionId
        )

        // 3. Domain Engine Execution (with Idempotency + Verification)
        val executionResult = executeIntentOnEngines(intent, cleanInput, context, effectiveIdempotencyKey)

        // 4. Construct Prompt
        val extraInstruction = if (intent.detectedLanguage == "en") {
            "Answer accurately, clearly, and naturally in the user's language."
        } else {
            "پاسخ دقیق، روان، غیرتکراری و کاملاً به زبان فارسی معیار بده. اطلاعات نامطمئن را قطعی اعلام نکن."
        }
        val prompt = AssistantPromptInput(
            question = cleanInput,
            context = context,
            toolResult = executionResult,
            instructions = extraInstruction,
            detectedLanguage = intent.detectedLanguage,
            personality = personality
        )

        // 5. Generate & Validate Response (streaming when callback is supplied)
        val outcome = if (onStreamingChunk != null) {
            responseGenerator.generateStreaming(
                prompt = prompt,
                isServiceAvailable = isOnline,
                onChunk = onStreamingChunk
            )
        } else {
            responseGenerator.generate(prompt, isServiceAvailable = isOnline)
        }

        val pendingType = executionResult?.pendingConfirmationType
        val pendingPayload = executionResult?.pendingConfirmationPayload
        val pendingStatus = if (pendingType != null) "PENDING" else null

        // 6. Persist in Session History
        return memoryManager.saveAssistantTurn(
            sessionId = sessionId,
            userMessage = if (skipUserMessagePersist) "" else cleanInput,
            answer = outcome.text,
            actionTag = executionResult?.takeIf { it.executed }?.actionTag,
            isError = outcome.isError,
            pendingActionType = pendingType,
            pendingActionPayload = pendingPayload,
            pendingActionStatus = pendingStatus
        )
    }

    suspend fun resolvePendingConfirmation(
        messageId: Long,
        approved: Boolean,
        sessionId: Long = 1L,
        recordUserReply: Boolean = false
    ): AssistantMessageEntity {
        val pendingMsg = memoryManager.getRecentMessages(sessionId, 25)
            .firstOrNull { it.id == messageId }
            ?: memoryManager.getPendingConfirmation(sessionId)

        if (pendingMsg == null || pendingMsg.pendingActionStatus != "PENDING") {
            return memoryManager.saveAssistantTurn(
                sessionId = sessionId,
                userMessage = if (recordUserReply) (if (approved) "تأیید" else "لغو") else "",
                answer = "عملیات در انتظار تأیید یافت نشد یا قبلاً تعیین وضعیت شده است."
            )
        }

        memoryManager.updateConfirmationStatus(
            messageId = pendingMsg.id,
            newStatus = if (approved) "CONFIRMED" else "CANCELLED"
        )

        if (!approved) {
            return memoryManager.saveAssistantTurn(
                sessionId = sessionId,
                userMessage = if (recordUserReply) "لغو" else "",
                answer = "عملیات لغو شد و تغییری در اطلاعات شما ایجاد نشد."
            )
        }

        val confirmKey = "confirm_${pendingMsg.id}_${pendingMsg.pendingActionType}"
        val result = when (pendingMsg.pendingActionType) {
            "DELETE_TASK" -> taskEngine.confirmDeleteTask(pendingMsg.pendingActionPayload)
            "DELETE_GOAL" -> goalEngine.confirmDeleteGoal(pendingMsg.pendingActionPayload)
            "DELETE_HABIT" -> habitEngine.confirmDeleteHabit(pendingMsg.pendingActionPayload)
            "RESCHEDULE_PLAN" -> planningEngine.confirmReschedulePlan(pendingMsg.pendingActionPayload)
            "APPLY_STRUCTURED_PLAN" -> planningEngine.applyStructuredPlan(pendingMsg.pendingActionPayload, confirmKey)
            "ADJUST_GOAL_TIMELINE" -> goalEngine.confirmAdjustGoalTimeline(pendingMsg.pendingActionPayload)
            "SAVE_MEMORY" -> {
                val json = pendingMsg.pendingActionPayload?.let { runCatching { JSONObject(it) }.getOrNull() }
                val level = json?.optString("level", "PREFERENCE") ?: "PREFERENCE"
                val content = json?.optString("content", "")?.trim().orEmpty()
                when {
                    content.isBlank() -> ToolExecutionResult(false, null, "محتوای حافظه معتبر نبود.")
                    memoryManager.containsSensitivePersonalData(content) ->
                        ToolExecutionResult(
                            executed = false,
                            actionTag = null,
                            summaryText = "برای حفظ امنیت حریم خصوصی، داده‌های حساس مثل رمز عبور، شماره کارت یا کد ملی در حافظه دستیار ذخیره نمی‌شوند."
                        )
                    else -> {
                        val savedId = memoryManager.saveMemoryWithConsent(level, content, consentGranted = true)
                        ToolExecutionResult(
                            executed = true,
                            actionTag = "MEMORY_SAVED",
                            summaryText = "اطلاعات «$content» با رضایت شما در حافظه دستیار ذخیره شد. هر زمان می‌توانید از بخش حافظه آن را مشاهده، ویرایش یا حذف کنید.",
                            createdEntityId = savedId
                        )
                    }
                }
            }
            else -> ToolExecutionResult(false, null, "نوع عملیات تأییدی نامشخص است.")
        }

        return memoryManager.saveAssistantTurn(
            sessionId = sessionId,
            userMessage = if (recordUserReply) "تأیید" else "",
            answer = result.summaryText,
            actionTag = result.takeIf { it.executed }?.actionTag
        )
    }

    private suspend fun executeIntentOnEngines(
        intent: DetectedIntent,
        userMessage: String,
        context: MemoryContext,
        idempotencyKey: String
    ): ToolExecutionResult? {
        if (!intent.requiresTool || intent.tool.isNullOrBlank() || intent.tool == "NONE") {
            return null
        }
        val params = intent.parametersJson?.let { runCatching { JSONObject(it) }.getOrNull() }

        return when (intent.tool.uppercase()) {
            "CREATE_TASK" -> taskEngine.createTask(params, userMessage, idempotencyKey)
            "EDIT_TASK" -> taskEngine.editTask(params, userMessage)
            "COMPLETE_TASK" -> taskEngine.completeTask(params, userMessage, idempotencyKey)
            "DELETE_TASK" -> taskEngine.requestDeleteTask(params, userMessage)
            "QUERY_HIGH_PRIORITY" -> taskEngine.queryHighPriorityTasks()
            "CREATE_HABIT" -> habitEngine.createHabit(params, userMessage, idempotencyKey)
            "CHECK_HABIT" -> habitEngine.checkInHabit(params, userMessage)
            "HABIT_REPORT" -> habitEngine.analyzeHabitsReport()
            "DELETE_HABIT" -> habitEngine.requestDeleteHabit(params, userMessage)
            "CREATE_GOAL" -> goalEngine.createGoal(params, userMessage, idempotencyKey)
            "SPLIT_GOAL" -> goalEngine.splitGoal(params, userMessage)
            "CHECK_DELAYED_GOALS" -> goalEngine.checkDelayedGoalsAndSuggest()
            "DELETE_GOAL" -> goalEngine.requestDeleteGoal(params, userMessage)
            "DAILY_PLAN", "QUERY_SCHEDULE" -> {
                val isLight = userMessage.contains("سبک")
                val targetDayOffset = when {
                    params?.has("daysFromNow") == true -> params.optLong("daysFromNow", 0L).coerceIn(0L, 7L)
                    userMessage.contains("فردا") || userMessage.lowercase().contains("tomorrow") -> 1L
                    else -> 0L
                }
                val avail = extractAvailableMinutes(params, userMessage)
                planningEngine.buildDailyPlan(
                    memories = context.consentedMemories,
                    isLightPlan = isLight,
                    availableMinutesParam = avail,
                    targetDayOffset = targetDayOffset
                )
            }
            "WEEKLY_PLAN" -> planningEngine.buildWeeklyPlan(context.consentedMemories)
            "LONG_TERM_PLAN" -> planningEngine.buildLongTermPlan()
            "RESCHEDULE_PLAN" -> planningEngine.requestRescheduleOverdueOrToday(userMessage)
            "MORNING_REVIEW" -> dailyReviewEngine.runMorningCheckpoint(params, userMessage, idempotencyKey)
            "EVENING_REVIEW" -> {
                val energy = ReviewEnergyLevel.fromInput(
                    params?.optString("energyLevel")?.takeIf { it.isNotBlank() } ?: userMessage
                )
                val obstacle = ReviewObstacle.fromInput(
                    params?.optString("mainObstacle")?.takeIf { it.isNotBlank() } ?: userMessage
                )
                val note = params?.optString("note", "")?.trim().orEmpty()
                dailyReviewEngine.submitEveningReview(
                    energyLevel = energy,
                    mainObstacle = obstacle,
                    note = note,
                    idempotencyKey = idempotencyKey
                )
            }
            "WEEKLY_REVIEW" -> weeklyReviewEngine.generateWeeklyReview(idempotencyKey)
            "QUERY_WEEKLY_REPORT" -> recommendationEngine.analyzeAndRecommend(isWeeklyReport = true)
            "QUERY_SUMMARY" -> {
                val isWeekly = userMessage.contains("هفته")
                recommendationEngine.analyzeAndRecommend(isWeeklyReport = isWeekly)
            }
            "QUERY_UNFINISHED" -> recommendationEngine.buildUnfinishedTasksReport()
            "SEARCH_MEMORY" -> {
                val q = params?.optString("searchQuery", "")?.takeIf { it.isNotBlank() } ?: userMessage
                memoryManager.searchMemoryTool(q, context.sessionId)
            }
            "SAVE_MEMORY" -> {
                val level = intent.memoryCandidateLevel ?: params?.optString("memoryLevel", "PREFERENCE") ?: "PREFERENCE"
                val content = intent.memoryCandidateContent ?: params?.optString("memoryContent", userMessage) ?: userMessage
                if (memoryManager.containsSensitivePersonalData(content)) {
                    return ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "برای امنیت اطلاعات شما، موارد حساس مانند رمز عبور، شماره کارت یا کد ملی در حافظه دستیار ذخیره نمی‌شوند."
                    )
                }
                val payload = JSONObject().apply {
                    put("level", level)
                    put("content", content)
                }.toString()
                ToolExecutionResult(
                    executed = false,
                    actionTag = null,
                    summaryText = "آیا مایل هستی این مورد را با رضایت شما در حافظه بلندمدت دستیار ذخیره کنم تا در برنامه‌ریزی‌های آینده لحاظ شود؟\n\n«$content»",
                    pendingConfirmationType = "SAVE_MEMORY",
                    pendingConfirmationPayload = payload
                )
            }
            else -> null
        }
    }

    private fun extractAvailableMinutes(params: JSONObject?, raw: String): Int? {
        val fromParam = params?.takeIf { it.has("availableMinutes") && !it.isNull("availableMinutes") }
            ?.optInt("availableMinutes", -1)?.takeIf { it > 0 }
        if (fromParam != null) return fromParam
        val norm = PersianTextUtils.toEnglishDigits(raw)
        Regex("(\\d+)\\s*(ساعت|hour)").find(norm)?.let {
            return (it.groupValues[1].toIntOrNull() ?: return@let) * 60
        }
        Regex("(\\d+)\\s*(دقیقه|min)").find(norm)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }
}
