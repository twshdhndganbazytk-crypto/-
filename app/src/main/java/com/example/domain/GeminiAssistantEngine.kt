package com.example.domain

import android.util.Log
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.repository.PlannerRepository
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiAssistant"

class GeminiAssistantEngine(
    private val repository: PlannerRepository,
    private val offlineFallback: OfflineAssistantEngine = OfflineAssistantEngine(repository)
) {

    // Lazy initialization to prevent eager startup evaluation
    private val model by lazy {
        val actionItemSchema = Schema.obj(
            properties = mapOf(
                "type" to Schema.string(
                    description = "Action type: CREATE_GOAL, CREATE_TASK, CREATE_HABIT, CREATE_ROUTINE, COMPLETE_TASK, DELETE_TASK, SPLIT_GOAL, or NONE"
                ),
                "title" to Schema.string(
                    description = "Title of the goal, task, habit, or routine",
                    nullable = true
                ),
                "daysFromNow" to Schema.integer(
                    description = "Offset in days from today (0 for today, 1 for tomorrow, 30 for one month, etc.)",
                    nullable = true
                ),
                "time" to Schema.string(
                    description = "Time in HH:MM format (24-hour)",
                    nullable = true
                ),
                "priority" to Schema.integer(
                    description = "Priority from 1 to 3 (1=low, 2=medium, 3=high)",
                    nullable = true
                ),
                "frequency" to Schema.string(
                    description = "Frequency for habit: DAILY or WEEKLY",
                    nullable = true
                ),
                "goalId" to Schema.integer(
                    description = "ID of linked or target goal",
                    nullable = true
                ),
                "taskId" to Schema.integer(
                    description = "ID of task to complete or delete",
                    nullable = true
                ),
                "subtasks" to Schema.array(
                    items = Schema.string(),
                    description = "List of subtask titles if splitting a goal into steps",
                    nullable = true
                )
            ),
            optionalProperties = listOf(
                "title", "daysFromNow", "time", "priority", "frequency", "goalId", "taskId", "subtasks"
            )
        )

        val assistantResponseSchema = Schema.obj(
            properties = mapOf(
                "replyText" to Schema.string(
                    description = "The friendly, comprehensive, intelligent Persian reply to the user answering their question and explaining what was done"
                ),
                "actions" to Schema.array(
                    items = actionItemSchema,
                    description = "List of database actions to apply to the user's planner"
                )
            ),
            optionalProperties = listOf("actions")
        )

        val config = generationConfig {
            responseMimeType = "application/json"
            responseSchema = assistantResponseSchema
        }

        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = config
        )
    }

    suspend fun processUserMessage(rawInput: String, userName: String? = null): AssistantMessageEntity {
        val text = rawInput.trim()
        val today = JalaliCalendar.todayEpochDay()

        // 1. Record user's message in local chat history
        repository.addAssistantMessage(
            AssistantMessageEntity(
                text = text,
                isFromUser = true
            )
        )

        // 2. Attempt real Gemini inference with live app context
        return try {
            withTimeout(45_000L) {
                callGeminiWithAppContext(text, userName, today)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini call timed out, falling back to local engine", e)
            val fallback = offlineFallback.generateOfflineReply(text)
            val assistantMsg = AssistantMessageEntity(
                text = fallback.first + "\n\n(پاسخ از موتور محلی همراه تک1 به دلیل وقفه زمانی اینترنت)",
                isFromUser = false,
                actionTag = fallback.second ?: "FALLBACK_TIMEOUT"
            )
            repository.addAssistantMessage(assistantMsg)
            assistantMsg
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini call failed, falling back to local engine: ${e.message}", e)
            val fallback = offlineFallback.generateOfflineReply(text)
            val note = if (fallback.second != null) {
                "\n\n(دستور در پایگاه‌داده محلی اجرا شد)"
            } else {
                ""
            }
            val assistantMsg = AssistantMessageEntity(
                text = fallback.first + note,
                isFromUser = false,
                actionTag = fallback.second ?: "FALLBACK"
            )
            repository.addAssistantMessage(assistantMsg)
            assistantMsg
        }
    }

    private suspend fun callGeminiWithAppContext(
        userText: String,
        userName: String?,
        today: Long
    ): AssistantMessageEntity {
        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(today)

        // Gather real-time app snapshot
        val goals = repository.getGoalsOnce()
        val allActivities = repository.getAllActivitiesOnce()
        val habits = repository.getHabitsOnce()
        val routines = repository.getRoutinesOnce()

        val goalsSummary = if (goals.isEmpty()) {
            "هیچ هدفی هنوز ثبت نشده است."
        } else {
            goals.joinToString("\n") { g ->
                val endLabel = g.endEpochDay?.let { JalaliCalendar.epochDayToJalali(it).formatShort(true) } ?: "بدون مهلت"
                "- [شناسه: ${g.id}] عنوان: «${g.title}» | پیشرفت: ${g.progress}% | وضعیت: ${g.status} | تاریخ پایان: $endLabel"
            }
        }

        val todayTasks = allActivities.filter { it.dateEpochDay == today }
        val todayTasksSummary = if (todayTasks.isEmpty()) {
            "هیچ کاری برای امروز ثبت نشده است."
        } else {
            todayTasks.joinToString("\n") { t ->
                val time = t.startTimeMinutes?.let { PersianTextUtils.formatTimeFromMinutes(it) } ?: "بدون ساعت مشخص"
                val status = if (t.isCompleted) "انجام شده ✓" else "در انتظار انجام"
                "- [شناسه: ${t.id}] عنوان: «${t.title}» | ساعت: $time | اولویت: ${t.priority} | وضعیت: $status"
            }
        }

        val upcomingTasks = allActivities.filter { it.dateEpochDay > today && !it.isCompleted }.take(8)
        val upcomingTasksSummary = if (upcomingTasks.isEmpty()) {
            "کار آینده‌ای ثبت نشده است."
        } else {
            upcomingTasks.joinToString("\n") { t ->
                val dateLabel = JalaliCalendar.epochDayToJalali(t.dateEpochDay).formatShort(true)
                "- [شناسه: ${t.id}] عنوان: «${t.title}» | تاریخ: $dateLabel"
            }
        }

        val habitsSummary = if (habits.isEmpty()) {
            "هیچ عادتی هنوز تعریف نشده است."
        } else {
            habits.joinToString("\n") { h ->
                "- [شناسه: ${h.id}] «${h.title}» | تکرار: ${h.frequencyType} | زنجیره فعلی: ${h.currentStreak} روز | بهترین زنجیره: ${h.bestStreak} روز"
            }
        }

        val routinesSummary = if (routines.isEmpty()) {
            "هیچ روتینی هنوز ثبت نشده است."
        } else {
            routines.joinToString("\n") { r ->
                val time = PersianTextUtils.formatTime(r.executionHour, r.executionMinute)
                "- [شناسه: ${r.id}] «${r.title}» در ساعت $time | دفعات اجرا: ${r.completionCount}"
            }
        }

        val prompt = """
            شما «دستیار هوشمند همراه تک1» هستید، یک هوش مصنوعی بسیار دانا، صمیمی، دلسوز، توانمند و کاملاً مسلط به زبان فارسی.
            شما دستیار ارشد و مربی بهره‌وری کاربر در اپلیکیشن همراه تک1 هستید و به کل پایگاه‌داده و بخش‌های برنامه دسترسی کامل دارید.

            اطلاعات زنده برنامه در این لحظه:
            - تاریخ امروز: $todayJalali
            - نام کاربر: ${userName?.takeIf { it.isNotBlank() } ?: "کاربر گرامی"}

            اهداف ثبت‌شده کاربر:
            $goalsSummary

            کارهای امروز کاربر:
            $todayTasksSummary

            کارهای آینده کاربر:
            $upcomingTasksSummary

            عادت‌های کاربر:
            $habitsSummary

            روتین‌های کاربر:
            $routinesSummary

            قوانین و رفتار:
            1. شما به کل برنامه دسترسی مستقیم دارید! به هر سوالی درباره کارهای امروز، پیشرفت اهداف، عادت‌ها، اولویت‌بندی، زمان‌بندی روزانه، انگیزه و بهره‌وری، یا سوالات عمومی کاربر با لحنی مهربان، حرفه‌ای، محترمانه و پرانرژی پاسخ دهید.
            2. هرگاه کاربر خواست هدفی ایجاد کند، کاری به برنامه اضافه کند، عادتی بسازد، روتینی ثبت کند، کاری را تیک بزند یا حذف کند، یا هدفی را خرد کند، اکشن یا اکشن‌های مناسب را در آرایه actions قرار دهید تا بلافاصله روی دیتابیس گوشی کاربر اعمال شود.
            3. نوع اکشن‌ها:
               - "CREATE_GOAL": با title, daysFromNow (پیش‌فرض 30), priority (1 تا 3)
               - "CREATE_TASK": با title, daysFromNow (0 برای امروز، 1 برای فردا)، time (مثلا "18:00")، priority (1 تا 3)، goalId (در صورت وجود)
               - "CREATE_HABIT": با title, frequency ("DAILY" یا "WEEKLY")
               - "CREATE_ROUTINE": با title, time (مثلا "08:00")
               - "COMPLETE_TASK": با taskId برای علامت زدن کار به عنوان انجام شده
               - "DELETE_TASK": با taskId برای حذف کار
               - "SPLIT_GOAL": با goalId و subtasks (لیست عناوین کارهای خرد شده)
            4. اگر درخواست کاربر نیاز به تغییر دیتابیس ندارد (مانند سلام، سوالات، تحلیل برنامه، راهنمایی و ...)، آرایه actions را خالی بگذارید.
            5. در فیلد replyText، پاسخی صمیمی و روان بنویسید و اگر کاری یا هدفی در برنامه ثبت یا تکمیل شد، آن را به کاربر اطلاع دهید.

            پیام کاربر:
            $userText
        """.trimIndent()

        val response = model.generateContent(prompt)
        val jsonText = response.text ?: throw IllegalStateException("Empty response from Gemini")
        Log.d(TAG, "Gemini response JSON: $jsonText")

        val json = JSONObject(jsonText)
        val replyText = json.optString("replyText", "دستور شما با موفقیت پردازش شد.")
        val actionsArray = json.optJSONArray("actions")

        val actionTags = mutableListOf<String>()

        if (actionsArray != null) {
            for (i in 0 until actionsArray.length()) {
                val action = actionsArray.getJSONObject(i)
                val type = action.optString("type", "NONE").uppercase()
                when (type) {
                    "CREATE_GOAL" -> {
                        val title = action.optString("title", "").trim()
                        if (title.isNotBlank()) {
                            val days = action.optLong("daysFromNow", 30L).coerceIn(1L, 3650L)
                            val priority = action.optInt("priority", 2).coerceIn(1, 3)
                            repository.saveGoal(
                                GoalEntity(
                                    title = title,
                                    startEpochDay = today,
                                    endEpochDay = today + days,
                                    status = "ACTIVE",
                                    priority = priority
                                )
                            )
                            actionTags.add("GOAL_CREATED")
                        }
                    }
                    "CREATE_TASK" -> {
                        val title = action.optString("title", "").trim()
                        if (title.isNotBlank()) {
                            val days = action.optLong("daysFromNow", 0L).coerceIn(0L, 365L)
                            val timeStr = action.optString("time", null)
                            val minutes = parseTimeToMinutes(timeStr)
                            val priority = action.optInt("priority", 2).coerceIn(1, 3)
                            val goalId = if (action.has("goalId") && !action.isNull("goalId")) {
                                action.optLong("goalId").takeIf { it > 0 }
                            } else null
                            repository.saveActivity(
                                ActivityTaskEntity(
                                    title = title,
                                    dateEpochDay = today + days,
                                    startTimeMinutes = minutes,
                                    priority = priority,
                                    goalId = goalId
                                )
                            )
                            actionTags.add("TASK_CREATED")
                        }
                    }
                    "CREATE_HABIT" -> {
                        val title = action.optString("title", "").trim()
                        if (title.isNotBlank()) {
                            val freq = if (action.optString("frequency").uppercase() == "WEEKLY") "WEEKLY" else "DAILY"
                            repository.saveHabit(
                                HabitEntity(
                                    title = title,
                                    frequencyType = freq,
                                    targetDaysPerWeek = if (freq == "WEEKLY") 3 else 7,
                                    startEpochDay = today,
                                    status = "ACTIVE"
                                )
                            )
                            actionTags.add("HABIT_CREATED")
                        }
                    }
                    "CREATE_ROUTINE" -> {
                        val title = action.optString("title", "").trim()
                        if (title.isNotBlank()) {
                            val timeStr = action.optString("time", "08:00")
                            val (h, m) = parseHourAndMinute(timeStr)
                            repository.saveRoutine(
                                RoutineEntity(
                                    title = title,
                                    executionHour = h,
                                    executionMinute = m,
                                    isActive = true
                                )
                            )
                            actionTags.add("ROUTINE_CREATED")
                        }
                    }
                    "COMPLETE_TASK" -> {
                        val taskId = action.optLong("taskId", 0L)
                        if (taskId > 0) {
                            val task = repository.getActivityById(taskId)
                            if (task != null && !task.isCompleted) {
                                repository.toggleActivityComplete(task)
                                actionTags.add("TASK_COMPLETED")
                            }
                        }
                    }
                    "DELETE_TASK" -> {
                        val taskId = action.optLong("taskId", 0L)
                        if (taskId > 0) {
                            val task = repository.getActivityById(taskId)
                            if (task != null) {
                                repository.deleteActivity(task)
                                actionTags.add("TASK_DELETED")
                            }
                        }
                    }
                    "SPLIT_GOAL" -> {
                        val goalId = if (action.has("goalId") && !action.isNull("goalId")) action.optLong("goalId") else null
                        val subtasks = action.optJSONArray("subtasks")
                        if (subtasks != null && subtasks.length() > 0) {
                            for (sIdx in 0 until subtasks.length()) {
                                val subTitle = subtasks.optString(sIdx, "").trim()
                                if (subTitle.isNotBlank()) {
                                    repository.saveActivity(
                                        ActivityTaskEntity(
                                            title = subTitle,
                                            goalId = if (goalId != null && goalId > 0) goalId else null,
                                            dateEpochDay = today + sIdx.toLong(),
                                            startTimeMinutes = (9 + sIdx).coerceAtMost(21) * 60,
                                            priority = if (sIdx == 0) 3 else 2
                                        )
                                    )
                                }
                            }
                            actionTags.add("GOAL_SPLIT")
                        }
                    }
                }
            }
        }

        val tag = if (actionTags.isNotEmpty()) actionTags.first() else null
        val assistantMsg = AssistantMessageEntity(
            text = replyText,
            isFromUser = false,
            actionTag = tag
        )
        repository.addAssistantMessage(assistantMsg)
        return assistantMsg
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
