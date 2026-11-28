package com.example.domain

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.repository.PlannerRepository
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

class OfflineAssistantEngine(private val repository: PlannerRepository) {

    suspend fun processUserMessage(rawInput: String): AssistantMessageEntity {
        val text = rawInput.trim()
        repository.addAssistantMessage(
            AssistantMessageEntity(
                text = text,
                isFromUser = true
            )
        )
        val reply = generateOfflineReply(text)
        val assistantMsg = AssistantMessageEntity(
            text = reply.first,
            isFromUser = false,
            actionTag = reply.second
        )
        repository.addAssistantMessage(assistantMsg)
        return assistantMsg
    }

    suspend fun generateOfflineReply(text: String): Pair<String, String?> {
        val normalized = PersianTextUtils.toEnglishDigits(text)
        val today = JalaliCalendar.todayEpochDay()

        return when {
            isHelpQuery(normalized) -> helpReply()
            isSummaryQuery(normalized) -> buildDailySummary(today)
            isUnfinishedQuery(normalized) -> buildUnfinishedList(today)
            isScheduleQuery(normalized) -> buildSuggestedSchedule(today)
            isSplitGoalQuery(normalized) -> splitGoalIntoSubtasks(normalized, today)
            isCreateGoalCommand(normalized) -> createGoalFromCommand(text, normalized, today)
            isCreateHabitCommand(normalized) -> createHabitFromCommand(text, normalized, today)
            isCreateTaskCommand(normalized) -> createTaskFromCommand(text, normalized, today)
            else -> fallbackRuleReply()
        }
    }

    private fun isHelpQuery(s: String): Boolean =
        s.contains("راهنما") || s.contains("کمک") || s.contains("چه کارهایی") || s == "سلام"

    private fun isSummaryQuery(s: String): Boolean =
        (s.contains("خلاصه") || s.contains("پیشرفت") || s.contains("گزارش")) &&
            !s.contains("هدف جدید") && !s.contains("کار جدید")

    private fun isUnfinishedQuery(s: String): Boolean =
        s.contains("انجام نشده") || s.contains("باقیمانده") || s.contains("کارهای امروز") || s.contains("ناتمام")

    private fun isScheduleQuery(s: String): Boolean =
        s.contains("برنامه روزانه") || s.contains("پیشنهاد برنامه") || s.contains("برنامه امروز") || s.contains("زمان‌بندی")

    private fun isSplitGoalQuery(s: String): Boolean =
        s.contains("تقسیم") || s.contains("خرد کن") || s.contains("مراحل هدف")

    private fun isCreateGoalCommand(s: String): Boolean =
        s.startsWith("هدف") || s.contains("ساخت هدف") || s.contains("هدف جدید") || s.contains("ایجاد هدف")

    private fun isCreateHabitCommand(s: String): Boolean =
        s.startsWith("عادت") || s.contains("ساخت عادت") || s.contains("عادت جدید") || s.contains("ایجاد عادت")

    private fun isCreateTaskCommand(s: String): Boolean =
        s.startsWith("کار") || s.startsWith("فعالیت") || s.contains("افزودن کار") ||
            s.contains("اضافه کردن کار") || s.contains("فعالیت جدید") || s.contains("کار جدید") ||
            s.contains("ایجاد فعالیت") || s.contains("اضافه کن")

    private fun helpReply(): Pair<String, String?> =
        """
        سلام! من دستیار آفلاین همراه تک1 هستم و با قوانین محلی (بدون نیاز به اینترنت یا سرور) روی پایگاه‌داده گوشی شما کار می‌کنم.
        
        دستورهای پشتیبانی‌شده:
        • ساخت هدف [عنوان هدف]
        • افزودن کار [عنوان] ساعت ۱۸
        • ساخت عادت [عنوان عادت]
        • تقسیم آخرین هدف (یا: هدف [نام] را تقسیم کن)
        • پیشنهاد برنامه روزانه
        • نمایش کارهای انجام نشده امروز
        • خلاصه پیشرفت روزانه
        """.trimIndent() to "GUIDE"

    private suspend fun createGoalFromCommand(
        original: String,
        normalized: String,
        today: Long
    ): Pair<String, String?> {
        var title = original
            .replace(Regex("^(ساخت|ایجاد|افزودن)\\s*هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^هدف\\s*(جدید)?[:：]?\\s*"), "")
            .trim()

        var endDay = today + 30
        if (normalized.contains("هفته")) {
            endDay = today + 7
            title = title.replace(Regex("تا\\s*یک\\s*هفته\\s*(آینده)?"), "").trim()
        } else if (normalized.contains("ماه")) {
            endDay = today + 30
            title = title.replace(Regex("تا\\s*یک\\s*ماه\\s*(آینده)?"), "").trim()
        } else if (normalized.contains("روز")) {
            val match = Regex("(\\d+)\\s*روز").find(normalized)
            val days = match?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 365) ?: 14
            endDay = today + days
        }

        if (title.isBlank()) {
            return "لطفاً عنوان هدف را هم بنویسید؛ مثلاً: «ساخت هدف مطالعه ۱۰ کتاب تا یک ماه آینده»." to null
        }

        val goalId = repository.saveGoal(
            GoalEntity(
                title = title,
                startEpochDay = today,
                endEpochDay = endDay,
                status = "ACTIVE",
                priority = 2
            )
        )
        val endLabel = JalaliCalendar.epochDayToJalali(endDay).formatShort(true)
        return "هدف «$title» در پایگاه‌داده محلی ثبت شد (شناسه ${PersianTextUtils.formatInt(goalId.toInt())}، پایان: $endLabel). می‌توانید از من بگویید «هدف را تقسیم کن» تا کارهای کوچک آن را بسازم." to "GOAL_CREATED"
    }

    private suspend fun createHabitFromCommand(
        original: String,
        normalized: String,
        today: Long
    ): Pair<String, String?> {
        val title = original
            .replace(Regex("^(ساخت|ایجاد|افزودن)\\s*عادت\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^عادت\\s*(جدید)?[:：]?\\s*"), "")
            .trim()

        if (title.isBlank()) {
            return "لطفاً نام عادت را بنویسید؛ مثلاً: «ساخت عادت نوشیدن ۸ لیوان آب»." to null
        }

        val freq = if (normalized.contains("هفتگی")) "WEEKLY" else "DAILY"
        repository.saveHabit(
            HabitEntity(
                title = title,
                frequencyType = freq,
                targetDaysPerWeek = if (freq == "WEEKLY") 3 else 7,
                startEpochDay = today,
                status = "ACTIVE"
            )
        )
        return "عادت فعال «$title» با موفقیت ساخته و در بخش عادت‌ها ذخیره شد." to "HABIT_CREATED"
    }

    private suspend fun createTaskFromCommand(
        original: String,
        normalized: String,
        today: Long
    ): Pair<String, String?> {
        var targetDay = today
        var dateLabel = "امروز"
        if (normalized.contains("فردا")) {
            targetDay = today + 1
            dateLabel = "فردا"
        }

        val timeRegex = Regex("ساعت\\s*(\\d{1,2})(?:[:：](\\d{1,2}))?")
        val timeMatch = timeRegex.find(normalized)
        val startMinutes = timeMatch?.let {
            val h = it.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 9
            val m = it.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
            h * 60 + m
        }

        val priority = when {
            normalized.contains("مهم") || normalized.contains("فوری") || normalized.contains("بالا") -> 3
            normalized.contains("کم") -> 1
            else -> 2
        }

        val title = original
            .replace(Regex("^(افزودن|اضافه کردن|ایجاد|ساخت)\\s*(کار|فعالیت)\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^(کار|فعالیت)\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("ساعت\\s*[۰-۹0-9]{1,2}(?:[:：][۰-۹0-9]{1,2})?"), "")
            .replace("برای فردا", "")
            .replace("برای امروز", "")
            .replace("فردا", "")
            .replace("امروز", "")
            .replace("اضافه کن", "")
            .trim()

        if (title.isBlank()) {
            return "لطفاً عنوان فعالیت را بنویسید؛ مثلاً: «افزودن کار مرور جزوه ساعت ۱۷»." to null
        }

        repository.saveActivity(
            ActivityTaskEntity(
                title = title,
                dateEpochDay = targetDay,
                startTimeMinutes = startMinutes,
                priority = priority
            )
        )
        val timeText = startMinutes?.let { " در ساعت ${PersianTextUtils.formatTimeFromMinutes(it)}" } ?: ""
        return "فعالیت «$title» برای $dateLabel$timeText ثبت و در برنامه روزانه ذخیره شد." to "TASK_CREATED"
    }

    private suspend fun splitGoalIntoSubtasks(normalized: String, today: Long): Pair<String, String?> {
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        if (goals.isEmpty()) {
            return "هنوز هدفی ثبت نشده است. ابتدا یک هدف بسازید (مثلاً: «ساخت هدف یادگیری کاتلین»)." to null
        }

        val targetGoal = goals.firstOrNull { g ->
            normalized.contains(PersianTextUtils.toEnglishDigits(g.title))
        } ?: goals.first()

        val subtasks = listOf(
            "تعریف نقشه راه و منابع برای «${targetGoal.title}»",
            "انجام اولین گام عملی «${targetGoal.title}» (۳۰ دقیقه)",
            "بررسی موانع و تنظیم زمان‌بندی هفتگی «${targetGoal.title}»",
            "ارزیابی پیشرفت میانی «${targetGoal.title}»"
        )

        subtasks.forEachIndexed { idx, taskTitle ->
            repository.saveActivity(
                ActivityTaskEntity(
                    title = taskTitle,
                    goalId = targetGoal.id,
                    categoryId = targetGoal.categoryId,
                    dateEpochDay = today + idx.toLong(),
                    startTimeMinutes = (10 + idx) * 60,
                    priority = if (idx == 0) 3 else 2
                )
            )
        }

        return "هدف «${targetGoal.title}» به ۴ فعالیت مرحله‌ای در روزهای آینده تقسیم و به هدف متصل شد:\n" +
            subtasks.mapIndexed { i, t -> "${PersianTextUtils.formatInt(i + 1)}. $t" }.joinToString("\n") to "GOAL_SPLIT"
    }

    private suspend fun buildUnfinishedList(today: Long): Pair<String, String?> {
        val pendingTasks = repository.getActivitiesForDayOnce(today).filter { !it.isCompleted }
        if (pendingTasks.isEmpty()) {
            return "عالی! هیچ فعالیت انجام‌نشده‌ای برای امروز وجود ندارد." to "UNFINISHED"
        }
        val lines = pendingTasks.mapIndexed { idx, task ->
            val timeStr = task.startTimeMinutes?.let { " (${PersianTextUtils.formatTimeFromMinutes(it)})" } ?: ""
            "${PersianTextUtils.formatInt(idx + 1)}. ${task.title}$timeStr"
        }
        return "کارهای انجام‌نشده امروز (${PersianTextUtils.formatInt(pendingTasks.size)} مورد):\n" +
            lines.joinToString("\n") to "UNFINISHED"
    }

    private suspend fun buildSuggestedSchedule(today: Long): Pair<String, String?> {
        val tasks = repository.getActivitiesForDayOnce(today).filter { !it.isCompleted }
            .sortedWith(compareByDescending<ActivityTaskEntity> { it.priority }.thenBy { it.startTimeMinutes ?: Int.MAX_VALUE })
        val habits = repository.getHabitsOnce().filter { it.status == "ACTIVE" }
        val routines = repository.getRoutinesOnce().filter { it.isActive }

        if (tasks.isEmpty() && habits.isEmpty() && routines.isEmpty()) {
            return "برای پیشنهاد برنامه، ابتدا چند فعالیت، عادت یا روتین ثبت کنید یا از من بخواهید برایتان بسازم." to null
        }

        val sb = StringBuilder("پیشنهاد برنامه هوشمند امروز (${JalaliCalendar.formatEpochDayWithWeekday(today)}):\n\n")
        if (routines.isNotEmpty()) {
            sb.append("• روتین‌ها:\n")
            routines.forEach {
                sb.append("  - ${PersianTextUtils.formatTime(it.executionHour, it.executionMinute)}: ${it.title}\n")
            }
        }
        if (tasks.isNotEmpty()) {
            sb.append("• اولویت‌بندی فعالیت‌ها:\n")
            var fallbackHour = 9
            tasks.forEach { t ->
                val timeLabel = t.startTimeMinutes?.let {
                    PersianTextUtils.formatTimeFromMinutes(it)
                } ?: run {
                    val h = fallbackHour.coerceAtMost(21)
                    fallbackHour += 2
                    PersianTextUtils.formatTime(h, 0)
                }
                val prio = PriorityLevel.fromValue(t.priority).persianLabel
                sb.append("  - ساعت $timeLabel: ${t.title} (اولویت $prio)\n")
            }
        }
        if (habits.isNotEmpty()) {
            sb.append("• عادت‌های امروز:\n")
            habits.forEach { h ->
                sb.append("  - ${h.title} (زنجیره فعلی: ${PersianTextUtils.formatInt(h.currentStreak)} روز)\n")
            }
        }
        return sb.toString().trim() to "SCHEDULE"
    }

    private suspend fun buildDailySummary(today: Long): Pair<String, String?> {
        val todayTasks = repository.getActivitiesForDayOnce(today)
        val doneTasks = todayTasks.count { it.isCompleted }
        val activeGoals = repository.getGoalsOnce().count { it.status == "ACTIVE" }
        val completedGoals = repository.getGoalsOnce().count { it.status == "COMPLETED" }
        val activeHabits = repository.getHabitsOnce().count { it.status == "ACTIVE" }

        val rate = if (todayTasks.isEmpty()) 0 else (doneTasks * 100) / todayTasks.size
        return """
            خلاصه پیشرفت امروز (${JalaliCalendar.epochDayToJalali(today).formatFull(true)}):
            • فعالیت‌های امروز: ${PersianTextUtils.formatInt(doneTasks)} از ${PersianTextUtils.formatInt(todayTasks.size)} انجام شده (${PersianTextUtils.formatInt(rate)}٪)
            • عادت‌های فعال: ${PersianTextUtils.formatInt(activeHabits)} مورد
            • هدف‌های فعال: ${PersianTextUtils.formatInt(activeGoals)} مورد | تکمیل‌شده: ${PersianTextUtils.formatInt(completedGoals)} مورد
        """.trimIndent() to "SUMMARY"
    }

    private fun fallbackRuleReply(): Pair<String, String?> =
        """
        این دستیار به‌صورت آفلاین و مبتنی بر قوانین محلی کار می‌کند و به مدل ابری متصل نیست.
        برای اجرای خودکار دستور در پایگاه‌داده از عبارت‌های زیر استفاده کنید:
        • «ساخت هدف یادگیری زبان تا یک ماه آینده»
        • «افزودن کار تمرین روزانه ساعت ۱۸»
        • «ساخت عادت مطالعه شبانه»
        • «تقسیم آخرین هدف»
        • «پیشنهاد برنامه روزانه»
        • «خلاصه پیشرفت»
        """.trimIndent() to null
}
