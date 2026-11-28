package com.example.domain.assistant

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.repository.PlannerRepository
import com.example.domain.OfflineAssistantEngine
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import org.json.JSONObject

class PlannerAssistantTools(
    private val repository: PlannerRepository,
    private val offlineFallback: OfflineAssistantEngine = OfflineAssistantEngine(repository)
) : AssistantTools {

    override suspend fun execute(
        tool: String?,
        userMessage: String,
        parametersJson: String?
    ): ToolExecutionResult? {
        if (tool.isNullOrBlank() || tool.uppercase() == "NONE") return null

        val today = JalaliCalendar.todayEpochDay()
        val params = parametersJson?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }

        return when (tool.uppercase()) {
            "CREATE_GOAL" -> executeCreateGoal(params, userMessage, today)
            "CREATE_TASK" -> executeCreateTask(params, userMessage, today)
            "CREATE_HABIT" -> executeCreateHabit(params, userMessage, today)
            "CREATE_ROUTINE" -> executeCreateRoutine(params, userMessage)
            "COMPLETE_TASK" -> executeCompleteTask(params, userMessage, today)
            "DELETE_TASK" -> executeDeleteTask(params, userMessage, today)
            "SPLIT_GOAL" -> executeSplitGoal(params, userMessage, today)
            "QUERY_SUMMARY", "QUERY_UNFINISHED", "QUERY_SCHEDULE" -> {
                val reply = offlineFallback.generateOfflineReply(userMessage)
                ToolExecutionResult(
                    executed = true,
                    actionTag = reply.second ?: tool.uppercase(),
                    summaryText = reply.first
                )
            }
            else -> null
        }
    }

    private suspend fun executeCreateGoal(
        params: JSONObject?,
        userMessage: String,
        today: Long
    ): ToolExecutionResult {
        val rawTitle = params?.optString("title", "")?.trim().orEmpty()
        if (rawTitle.isNotBlank()) {
            val days = params?.optLong("daysFromNow", 30L)?.coerceIn(1L, 3650L) ?: 30L
            val priority = params?.optInt("priority", 2)?.coerceIn(1, 3) ?: 2
            val id = repository.saveGoal(
                GoalEntity(
                    title = rawTitle,
                    startEpochDay = today,
                    endEpochDay = today + days,
                    status = "ACTIVE",
                    priority = priority
                )
            )
            val endLabel = JalaliCalendar.epochDayToJalali(today + days).formatShort(true)
            return ToolExecutionResult(
                executed = true,
                actionTag = "GOAL_CREATED",
                summaryText = "هدف «$rawTitle» با شناسه $id ثبت شد (تاریخ پایان: $endLabel، اولویت: $priority)."
            )
        }
        val fallback = offlineFallback.generateOfflineReply(userMessage)
        return ToolExecutionResult(
            executed = fallback.second != null,
            actionTag = fallback.second,
            summaryText = fallback.first
        )
    }

    private suspend fun executeCreateTask(
        params: JSONObject?,
        userMessage: String,
        today: Long
    ): ToolExecutionResult {
        val rawTitle = params?.optString("title", "")?.trim().orEmpty()
        if (rawTitle.isNotBlank()) {
            val days = params?.optLong("daysFromNow", 0L)?.coerceIn(0L, 365L) ?: 0L
            val timeStr = params?.optString("time", null)
            val minutes = parseTimeToMinutes(timeStr)
            val priority = params?.optInt("priority", 2)?.coerceIn(1, 3) ?: 2
            val goalId = if (params != null && params.has("goalId") && !params.isNull("goalId")) {
                params.optLong("goalId").takeIf { it > 0 }
            } else null

            val id = repository.saveActivity(
                ActivityTaskEntity(
                    title = rawTitle,
                    dateEpochDay = today + days,
                    startTimeMinutes = minutes,
                    priority = priority,
                    goalId = goalId
                )
            )
            val timeDesc = minutes?.let { "ساعت ${PersianTextUtils.formatTimeFromMinutes(it)}" } ?: "بدون ساعت مشخص"
            val dayDesc = JalaliCalendar.epochDayToJalali(today + days).formatShort(true)
            return ToolExecutionResult(
                executed = true,
                actionTag = "TASK_CREATED",
                summaryText = "فعالیت «$rawTitle» با شناسه $id برای تاریخ $dayDesc ($timeDesc) ثبت شد."
            )
        }
        val fallback = offlineFallback.generateOfflineReply(userMessage)
        return ToolExecutionResult(
            executed = fallback.second != null,
            actionTag = fallback.second,
            summaryText = fallback.first
        )
    }

    private suspend fun executeCreateHabit(
        params: JSONObject?,
        userMessage: String,
        today: Long
    ): ToolExecutionResult {
        val rawTitle = params?.optString("title", "")?.trim().orEmpty()
        if (rawTitle.isNotBlank()) {
            val freq = if (params?.optString("frequency")?.uppercase() == "WEEKLY") "WEEKLY" else "DAILY"
            val id = repository.saveHabit(
                HabitEntity(
                    title = rawTitle,
                    frequencyType = freq,
                    targetDaysPerWeek = if (freq == "WEEKLY") 3 else 7,
                    startEpochDay = today,
                    status = "ACTIVE"
                )
            )
            return ToolExecutionResult(
                executed = true,
                actionTag = "HABIT_CREATED",
                summaryText = "عادت «$rawTitle» با شناسه $id و تکرار ${if (freq == "WEEKLY") "هفتگی" else "روزانه"} ذخیره شد."
            )
        }
        val fallback = offlineFallback.generateOfflineReply(userMessage)
        return ToolExecutionResult(
            executed = fallback.second != null,
            actionTag = fallback.second,
            summaryText = fallback.first
        )
    }

    private suspend fun executeCreateRoutine(
        params: JSONObject?,
        userMessage: String
    ): ToolExecutionResult {
        val rawTitle = params?.optString("title", "")?.trim().orEmpty()
        if (rawTitle.isNotBlank()) {
            val timeStr = params?.optString("time", "08:00")
            val (h, m) = parseHourAndMinute(timeStr)
            val id = repository.saveRoutine(
                RoutineEntity(
                    title = rawTitle,
                    executionHour = h,
                    executionMinute = m,
                    isActive = true
                )
            )
            val timeText = PersianTextUtils.formatTime(h, m)
            return ToolExecutionResult(
                executed = true,
                actionTag = "ROUTINE_CREATED",
                summaryText = "روتین «$rawTitle» با شناسه $id برای ساعت $timeText ثبت شد."
            )
        }
        return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "عنوان روتین مشخص نبود؛ لطفاً عنوان را از کاربر بپرس."
        )
    }

    private suspend fun executeCompleteTask(
        params: JSONObject?,
        userMessage: String,
        today: Long
    ): ToolExecutionResult {
        val taskId = params?.optLong("taskId", 0L) ?: 0L
        val targetTitle = params?.optString("title", "")?.trim().orEmpty()

        val task = when {
            taskId > 0L -> repository.getActivityById(taskId)
            targetTitle.isNotBlank() -> {
                val all = repository.getAllActivitiesOnce()
                all.firstOrNull { !it.isCompleted && it.title.contains(targetTitle, ignoreCase = true) }
                    ?: all.firstOrNull { !it.isCompleted && targetTitle.contains(it.title, ignoreCase = true) }
            }
            else -> {
                val todayPending = repository.getActivitiesForDayOnce(today).filter { !it.isCompleted }
                todayPending.firstOrNull { userMessage.contains(it.title, ignoreCase = true) }
            }
        }

        return if (task != null) {
            if (!task.isCompleted) {
                repository.toggleActivityComplete(task)
            }
            ToolExecutionResult(
                executed = true,
                actionTag = "TASK_COMPLETED",
                summaryText = "فعالیت «${task.title}» با موفقیت به عنوان انجام‌شده علامت‌گذاری شد."
            )
        } else {
            ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "فعالیت مورد نظر در برنامه پیدا نشد تا تیک بخورد."
            )
        }
    }

    private suspend fun executeDeleteTask(
        params: JSONObject?,
        userMessage: String,
        today: Long
    ): ToolExecutionResult {
        val taskId = params?.optLong("taskId", 0L) ?: 0L
        val targetTitle = params?.optString("title", "")?.trim().orEmpty()

        val task = when {
            taskId > 0L -> repository.getActivityById(taskId)
            targetTitle.isNotBlank() -> {
                val all = repository.getAllActivitiesOnce()
                all.firstOrNull { it.title.contains(targetTitle, ignoreCase = true) }
            }
            else -> {
                val todayTasks = repository.getActivitiesForDayOnce(today)
                todayTasks.firstOrNull { userMessage.contains(it.title, ignoreCase = true) }
            }
        }

        return if (task != null) {
            repository.deleteActivity(task)
            ToolExecutionResult(
                executed = true,
                actionTag = "TASK_DELETED",
                summaryText = "فعالیت «${task.title}» از برنامه حذف شد."
            )
        } else {
            ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "فعالیتی با این عنوان یا شناسه برای حذف پیدا نشد."
            )
        }
    }

    private suspend fun executeSplitGoal(
        params: JSONObject?,
        userMessage: String,
        today: Long
    ): ToolExecutionResult {
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        val goalId = if (params != null && params.has("goalId") && !params.isNull("goalId")) {
            params.optLong("goalId").takeIf { it > 0 }
        } else null
        val targetGoal = goalId?.let { id -> goals.firstOrNull { it.id == id } } ?: goals.firstOrNull()

        val subtasksArray = params?.optJSONArray("subtasks")
        if (targetGoal != null && subtasksArray != null && subtasksArray.length() > 0) {
            val createdTitles = mutableListOf<String>()
            for (idx in 0 until subtasksArray.length()) {
                val subTitle = subtasksArray.optString(idx, "").trim()
                if (subTitle.isNotBlank()) {
                    repository.saveActivity(
                        ActivityTaskEntity(
                            title = subTitle,
                            goalId = targetGoal.id,
                            categoryId = targetGoal.categoryId,
                            dateEpochDay = today + idx.toLong(),
                            startTimeMinutes = (9 + idx).coerceAtMost(21) * 60,
                            priority = if (idx == 0) 3 else 2
                        )
                    )
                    createdTitles.add(subTitle)
                }
            }
            if (createdTitles.isNotEmpty()) {
                return ToolExecutionResult(
                    executed = true,
                    actionTag = "GOAL_SPLIT",
                    summaryText = "هدف «${targetGoal.title}» به ${createdTitles.size} مرحله تقسیم و در برنامه ثبت شد: ${createdTitles.joinToString("، ")}"
                )
            }
        }

        val fallback = offlineFallback.generateOfflineReply("تقسیم آخرین هدف")
        return ToolExecutionResult(
            executed = fallback.second != null,
            actionTag = fallback.second,
            summaryText = fallback.first
        )
    }

    private fun parseTimeToMinutes(timeStr: String?): Int? {
        if (timeStr.isNullOrBlank()) return null
        val clean = PersianTextUtils.toEnglishDigits(timeStr).trim()
        val match = Regex("(\\d{1,2}):(\\d{1,2})").find(clean) ?: Regex("(\\d{1,2})").find(clean)
        return match?.let {
            val h = it.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: return null
            val m = if (it.groupValues.size > 2) it.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0 else 0
            h * 60 + m
        }
    }

    private fun parseHourAndMinute(timeStr: String?): Pair<Int, Int> {
        if (timeStr.isNullOrBlank()) return Pair(8, 0)
        val clean = PersianTextUtils.toEnglishDigits(timeStr).trim()
        val match = Regex("(\\d{1,2}):(\\d{1,2})").find(clean)
        if (match != null) {
            val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 8
            val m = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
            return Pair(h, m)
        }
        val hOnly = Regex("(\\d{1,2})").find(clean)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 23) ?: 8
        return Pair(hOnly, 0)
    }
}
