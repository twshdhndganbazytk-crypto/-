package com.example.domain.assistant

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.GoalMilestoneEntity
import com.example.data.local.entity.IdempotencyRecordEntity
import com.example.data.repository.PlannerRepository
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import org.json.JSONObject

class GoalManagementEngine(
    private val repository: PlannerRepository
) {

    suspend fun createGoal(
        params: JSONObject?,
        userMessage: String,
        idempotencyKey: String? = null
    ): ToolExecutionResult {
        if (!idempotencyKey.isNullOrBlank()) {
            repository.getIdempotencyRecord(idempotencyKey)?.let { existing ->
                return ToolExecutionResult(true, existing.resultTag, existing.resultMessage, createdEntityId = existing.createdEntityId)
            }
        }

        val today = JalaliCalendar.todayEpochDay()
        val normalized = PersianTextUtils.toEnglishDigits(userMessage)
        val rawTitle = params?.optString("title", "")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: extractGoalTitleFallback(userMessage)

        if (rawTitle.isBlank() || rawTitle.length < 2) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "بله، حتماً. برای ثبت هدف فقط این دو مورد را بگو:\n\n۱. **عنوان هدف** چیست؟\n۲. **تاریخ پایان** هدف چه روزی است؟ (مثلاً ۲۰ آذر ۱۴۰۵ یا «سه‌شنبه آینده»)"
            )
        }

        val daysFromNow = params?.takeIf { it.has("daysFromNow") && !it.isNull("daysFromNow") }
            ?.optLong("daysFromNow", -1L)
            ?.takeIf { it in 1L..3650L }
            ?: inferGoalDaysOffset(normalized, today)

        val endDay = today + daysFromNow
        val priority = params?.optInt("priority", 2)?.coerceIn(1, 3) ?: 2
        val description = params?.optString("description", "")?.trim().orEmpty()

        val id = repository.saveGoal(
            GoalEntity(
                title = rawTitle,
                description = description,
                startEpochDay = today,
                endEpochDay = endDay,
                status = "ACTIVE",
                priority = priority
            )
        )
        val verified = repository.getGoalById(id)
            ?: return ToolExecutionResult(false, null, "ذخیره هدف در پایگاه‌داده تأیید نشد.")

        val endLabel = JalaliCalendar.epochDayToJalali(endDay).formatShort(true)
        val summary = "هدف **«${verified.title}»** در پایگاه‌داده ثبت و تأیید شد (شناسه ${PersianTextUtils.formatInt(verified.id.toInt())}، تاریخ پایان: $endLabel). اگر بخواهی می‌توانم همین هدف را به مراحل کوچک (مایلستون) و کارهای روزانه تقسیم کنم."

        if (!idempotencyKey.isNullOrBlank()) {
            repository.saveIdempotencyRecord(
                IdempotencyRecordEntity(
                    idempotencyKey = idempotencyKey,
                    operationType = "CREATE_GOAL",
                    resultTag = "GOAL_CREATED",
                    resultMessage = summary,
                    createdEntityId = verified.id
                )
            )
        }

        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_CREATED",
            summaryText = summary,
            createdEntityId = verified.id
        )
    }

    suspend fun splitGoal(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        if (goals.isEmpty()) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "هنوز هدفی در برنامه ثبت نشده است. ابتدا عنوان و مهلت هدفت را بگو تا ثبتش کنم و بعد آن را به مراحل کوچک تقسیم کنیم."
            )
        }

        val goalId = params?.takeIf { it.has("goalId") && !it.isNull("goalId") }?.optLong("goalId")?.takeIf { it > 0 }
        val targetTitle = params?.optString("title", "")?.trim().orEmpty()
        val targetGoal = when {
            goalId != null -> goals.firstOrNull { it.id == goalId }
            targetTitle.isNotBlank() -> goals.firstOrNull { it.title.contains(targetTitle, ignoreCase = true) }
            else -> goals.firstOrNull { userMessage.contains(it.title, ignoreCase = true) }
        } ?: goals.first()

        val subtasksArray = params?.optJSONArray("subtasks")
        val extractedSubtasks = buildList {
            if (subtasksArray != null) {
                for (i in 0 until subtasksArray.length()) {
                    val item = subtasksArray.optString(i, "").trim()
                    if (item.isNotBlank()) add(item)
                }
            }
        }

        val finalSubtasks = if (extractedSubtasks.isNotEmpty()) {
            extractedSubtasks
        } else {
            listOf(
                "تعریف نقشه راه و منابع برای «${targetGoal.title}»",
                "انجام اولین گام عملی «${targetGoal.title}» (۳۰ دقیقه)",
                "بررسی موانع و تنظیم برنامه هفتگی «${targetGoal.title}»",
                "ارزیابی پیشرفت میانی «${targetGoal.title}»"
            )
        }

        val milestonesToSave = mutableListOf<GoalMilestoneEntity>()
        finalSubtasks.forEachIndexed { idx, stepTitle ->
            val taskId = repository.saveActivity(
                ActivityTaskEntity(
                    title = stepTitle,
                    goalId = targetGoal.id,
                    categoryId = targetGoal.categoryId,
                    dateEpochDay = today + idx.toLong(),
                    startTimeMinutes = (10 + idx).coerceAtMost(21) * 60,
                    durationMinutes = 45,
                    priority = if (idx == 0) 3 else 2
                )
            )
            milestonesToSave.add(
                GoalMilestoneEntity(
                    goalId = targetGoal.id,
                    title = stepTitle,
                    isCompleted = false,
                    orderIndex = idx,
                    targetEpochDay = today + idx.toLong(),
                    linkedActivityId = taskId
                )
            )
        }
        repository.saveGoalMilestones(milestonesToSave)
        val verifiedMilestones = repository.getGoalMilestonesOnce(targetGoal.id)

        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_SPLIT",
            summaryText = "هدف **«${targetGoal.title}»** به ${PersianTextUtils.formatInt(finalSubtasks.size)} مرحله (مایلستون) قابل اجرا تقسیم و به تقویم روزهای آینده متصل شد (مجموع مایلستون‌های ثبت‌شده: ${PersianTextUtils.formatInt(verifiedMilestones.size)}):\n" +
                finalSubtasks.mapIndexed { i, t -> "${PersianTextUtils.formatInt(i + 1)}. $t" }.joinToString("\n")
        )
    }

    suspend fun checkDelayedGoalsAndSuggest(): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val activeGoals = repository.getGoalsOnce().filter { it.status == "ACTIVE" }
        if (activeGoals.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "DELAYED_GOALS",
                summaryText = "در حال حاضر هدف فعالی برای بررسی تأخیر ثبت نشده است."
            )
        }

        val delayedList = activeGoals.mapNotNull { g ->
            val end = g.endEpochDay ?: return@mapNotNull null
            val totalSpan = (end - g.startEpochDay).coerceAtLeast(1L)
            val elapsed = (today - g.startEpochDay).coerceAtLeast(0L)
            val expectedPct = ((elapsed * 100) / totalSpan).toInt().coerceIn(0, 100)
            val lag = expectedPct - g.progress
            if (today > end || lag >= 20) {
                Triple(g, expectedPct, lag)
            } else null
        }

        if (delayedList.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "DELAYED_GOALS",
                summaryText = "همه اهداف فعال شما (${PersianTextUtils.formatInt(activeGoals.size)} هدف) طبق زمان‌بندی در مسیر طبیعی خود قرار دارند."
            )
        }

        val sb = StringBuilder("**اهداف عقب‌افتاده و نیازمند اصلاح (${PersianTextUtils.formatInt(delayedList.size)} هدف):**\n\n")
        delayedList.forEach { (g, expected, _) ->
            val end = g.endEpochDay ?: today
            val suggestedNewEnd = JalaliCalendar.epochDayToJalali(maxOf(today + 14, end + 14)).formatShort(true)
            val statusStr = if (today > end) "مهلت گذشته" else "عقب‌تر از برنامه (پیشرفت واقعی ${PersianTextUtils.formatInt(g.progress)}٪ در برابر انتظار ${PersianTextUtils.formatInt(expected)}٪)"
            sb.append("• **${g.title}** — $statusStr\n")
            sb.append("  پیشنهاد واقع‌بینانه: تمدید مهلت به $suggestedNewEnd و شکستن هدف به گام‌های روزانه ۲۵ دقیقه‌ای.\n")
        }

        val firstDelayed = delayedList.first().first
        val payload = JSONObject().apply {
            put("goalId", firstDelayed.id)
            put("extendDays", 14L)
        }.toString()

        return ToolExecutionResult(
            executed = true,
            actionTag = "DELAYED_GOALS",
            summaryText = sb.toString().trim() + "\n\nآیا تأیید می‌کنی مهلت هدف «${firstDelayed.title}» را ۲ هفته تمدید کنم؟",
            pendingConfirmationType = "ADJUST_GOAL_TIMELINE",
            pendingConfirmationPayload = payload
        )
    }

    suspend fun confirmAdjustGoalTimeline(payloadJson: String?): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val goalId = json?.optLong("goalId", 0L) ?: 0L
        val extendDays = json?.optLong("extendDays", 14L) ?: 14L
        val goal = repository.getGoalById(goalId)
            ?: return ToolExecutionResult(false, null, "هدف مورد نظر پیدا نشد.")
        val baseDay = maxOf(JalaliCalendar.todayEpochDay(), goal.endEpochDay ?: JalaliCalendar.todayEpochDay())
        val newEnd = baseDay + extendDays
        repository.updateGoal(goal.copy(endEpochDay = newEnd))
        val verified = repository.getGoalById(goalId)
            ?: return ToolExecutionResult(false, null, "به‌روزرسانی مهلت هدف تأیید نشد.")
        val label = JalaliCalendar.epochDayToJalali(newEnd).formatShort(true)
        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_UPDATED",
            summaryText = "مهلت هدف **«${verified.title}»** با موفقیت به **$label** تغییر یافت تا برنامه واقع‌بینانه‌تری داشته باشی.",
            createdEntityId = verified.id
        )
    }

    suspend fun requestDeleteGoal(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val goals = repository.getGoalsOnce()
        val title = params?.optString("title", "")?.trim().orEmpty()
        val target = goals.firstOrNull {
            (title.isNotBlank() && it.title.contains(title, ignoreCase = true)) ||
                userMessage.contains(it.title, ignoreCase = true)
        } ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "هدفی با این نام پیدا نشد."
        )

        val payload = JSONObject().apply {
            put("goalId", target.id)
            put("title", target.title)
        }.toString()

        return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "آیا مطمئنی می‌خواهی هدف **«${target.title}»** حذف شود؟",
            pendingConfirmationType = "DELETE_GOAL",
            pendingConfirmationPayload = payload
        )
    }

    suspend fun confirmDeleteGoal(payloadJson: String?): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val goalId = json?.optLong("goalId", 0L) ?: 0L
        val goal = repository.getGoalById(goalId)
            ?: return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "این هدف دیگر در برنامه وجود ندارد."
            )
        repository.deleteGoal(goalId)
        if (repository.getGoalById(goalId) != null) {
            return ToolExecutionResult(false, null, "حذف هدف در پایگاه‌داده تأیید نشد.")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_DELETED",
            summaryText = "هدف **«${goal.title}»** با تأیید شما حذف شد."
        )
    }

    private fun extractGoalTitleFallback(original: String): String {
        return original
            .replace(Regex("^(ساخت|ایجاد|افزودن|ثبت)\\s*هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("(برام|برای من|لطفا|لطفاً|میخوام|می‌خواهم|یک|یه)\\s*"), " ")
            .replace(Regex("(ثبت کن|بساز|اضافه کن|ایجاد کن)"), " ")
            .replace(Regex("تا\\s*.*$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun inferGoalDaysOffset(normalized: String, today: Long): Long {
        if (normalized.contains("دو هفته")) return 14L
        if (normalized.contains("هفته")) return 7L
        if (normalized.contains("ماه")) return 30L
        Regex("(\\d+)\\s*روز").find(normalized)?.let {
            return it.groupValues[1].toLongOrNull()?.coerceIn(1L, 365L) ?: 14L
        }
        val months = mapOf(
            "فروردین" to 1, "اردیبهشت" to 2, "خرداد" to 3,
            "تیر" to 4, "مرداد" to 5, "شهریور" to 6,
            "مهر" to 7, "آبان" to 8, "آذر" to 9,
            "دی" to 10, "بهمن" to 11, "اسفند" to 12
        )
        val match = Regex("(\\d{1,2})\\s+(فروردین|اردیبهشت|خرداد|تیر|مرداد|شهریور|مهر|آبان|آذر|دی|بهمن|اسفند)(?:\\s+(\\d{4}))?").find(normalized)
        if (match != null) {
            val day = match.groupValues[1].toIntOrNull()?.coerceIn(1, 31) ?: return 30L
            val month = months[match.groupValues[2]] ?: return 30L
            val todayJalali = JalaliCalendar.epochDayToJalali(today)
            val year = match.groupValues[3].toIntOrNull() ?: if (month < todayJalali.month) todayJalali.year + 1 else todayJalali.year
            val targetCal = java.util.Calendar.getInstance()
            val (gy, gm, gd) = JalaliCalendar.jalaliToGregorian(year, month, day.coerceAtMost(JalaliCalendar.daysInJalaliMonth(year, month)))
            targetCal.set(gy, gm - 1, gd, 0, 0, 0)
            return (JalaliCalendar.calendarToEpochDay(targetCal) - today).coerceAtLeast(1L)
        }
        return 30L
    }
}
