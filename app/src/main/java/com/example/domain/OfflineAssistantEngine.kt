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

    suspend fun generateOfflineReply(
        text: String,
        userName: String? = null,
        lastAssistantText: String? = null
    ): Pair<String, String?> {
        val trimmed = text.trim()
        val normalized = PersianTextUtils.toEnglishDigits(trimmed)
        val today = JalaliCalendar.todayEpochDay()

        // Multi-turn continuation if the previous AI turn asked for missing details
        if (!lastAssistantText.isNullOrBlank()) {
            when {
                lastAssistantText.contains("عنوان هدف") &&
                    !isGreeting(normalized) &&
                    !isHelpQuery(normalized) &&
                    !isCapabilityQuestion(normalized) -> {
                    return createGoalFromCommand(trimmed, normalized, today)
                }

                lastAssistantText.contains("عنوان کار یا فعالیت") &&
                    !isGreeting(normalized) &&
                    !isHelpQuery(normalized) &&
                    !isCapabilityQuestion(normalized) -> {
                    return createTaskFromCommand(trimmed, normalized, today)
                }

                lastAssistantText.contains("نام عادت") &&
                    !isGreeting(normalized) &&
                    !isHelpQuery(normalized) &&
                    !isCapabilityQuestion(normalized) -> {
                    return createHabitFromCommand(trimmed, normalized, today)
                }
            }
        }

        return when {
            isGreeting(normalized) -> greetingReply(userName)
            isHelpQuery(normalized) -> helpReply()
            isCapabilityQuestion(normalized) -> capabilityReply(normalized)
            isSummaryQuery(normalized) -> buildDailySummary(today, normalized)
            isUnfinishedQuery(normalized) -> buildUnfinishedList(today)
            isScheduleQuery(normalized) -> buildSuggestedSchedule(today, normalized)
            isSplitGoalQuery(normalized) -> splitGoalIntoSubtasks(normalized, today)
            isCreateGoalCommand(normalized) -> createGoalFromCommand(trimmed, normalized, today)
            isCreateHabitCommand(normalized) -> createHabitFromCommand(trimmed, normalized, today)
            isCreateTaskCommand(normalized) -> createTaskFromCommand(trimmed, normalized, today)
            else -> fallbackRuleReply(userName)
        }
    }

    private fun isGreeting(s: String): Boolean {
        val clean = s.replace("!", "").replace("؟", "").replace(".", "").trim()
        return clean in setOf(
            "سلام",
            "سلام خوبی",
            "سلام وقت بخیر",
            "درود",
            "صبح بخیر",
            "عصر بخیر",
            "شب بخیر",
            "خسته نباشی",
            "hi",
            "hello"
        )
    }

    private fun isHelpQuery(s: String): Boolean =
        s.contains("راهنما") || s.contains("چه کارهایی بلدی") || s.contains("چطور کار میکنی")

    private fun isCapabilityQuestion(s: String): Boolean {
        val asksCapability = s.contains("میتونی") || s.contains("می‌تونی") ||
            s.contains("میتوانی") || s.contains("می‌توانی") ||
            s.contains("کمکم کن") || s.contains("کمک کن") ||
            s.contains("چطور") || s.contains("آیا")
        if (!asksCapability) return false
        return s.contains("هدف") || s.contains("کار") || s.contains("فعالیت") || s.contains("عادت")
    }

    private fun isSummaryQuery(s: String): Boolean =
        (s.contains("خلاصه") || s.contains("پیشرفت") || s.contains("گزارش") || s.contains("عملکرد")) &&
            !s.contains("هدف جدید") && !s.contains("کار جدید")

    private fun isUnfinishedQuery(s: String): Boolean =
        s.contains("انجام نشده") || s.contains("باقیمانده") || s.contains("کارهای امروز") || s.contains("ناتمام")

    private fun isScheduleQuery(s: String): Boolean =
        s.contains("برنامه روزانه") || s.contains("پیشنهاد برنامه") ||
            s.contains("برنامه امروز") || s.contains("برنامه سبک") ||
            s.contains("برنامه قابل انجام") || s.contains("برنامه هفته") ||
            s.contains("برنامه این هفته") || s.contains("زمان‌بندی") || s.contains("بچین")

    private fun isSplitGoalQuery(s: String): Boolean =
        s.contains("تقسیم") || s.contains("خرد کن") || s.contains("مراحل هدف")

    private fun isCreateGoalCommand(s: String): Boolean =
        s.startsWith("هدف") || s.contains("ساخت هدف") || s.contains("هدف جدید") ||
            s.contains("ایجاد هدف") || s.contains("ثبت هدف") ||
            (s.contains("هدف") && (s.contains("بساز") || s.contains("ثبت") || s.contains("اضافه")))

    private fun isCreateHabitCommand(s: String): Boolean =
        s.startsWith("عادت") || s.contains("ساخت عادت") || s.contains("عادت جدید") ||
            s.contains("ایجاد عادت") || s.contains("ثبت عادت") ||
            (s.contains("عادت") && (s.contains("بساز") || s.contains("ثبت") || s.contains("اضافه")))

    private fun isCreateTaskCommand(s: String): Boolean =
        s.startsWith("کار") || s.startsWith("فعالیت") || s.contains("افزودن کار") ||
            s.contains("اضافه کردن کار") || s.contains("فعالیت جدید") || s.contains("کار جدید") ||
            s.contains("ایجاد فعالیت") || s.contains("اضافه کن") || s.contains("ثبت کار")

    private fun resolveDisplayName(userName: String?): String? {
        val clean = userName?.trim().orEmpty()
        if (clean.isBlank() || clean == "کاربر همراه تک1" || clean == "کاربر گرامی") {
            return null
        }
        return clean
    }

    private fun greetingReply(userName: String?): Pair<String, String?> {
        val name = resolveDisplayName(userName)
        val hello = if (name != null) "سلام $name! \uD83C\uDF31" else "سلام! \uD83C\uDF31"
        return "$hello\nدر خدمتم. می‌خواهی برای امروز برنامه‌ریزی کنیم، کاری ثبت کنیم، یا وضعیت هدف‌ها و عادت‌هایت را بررسی کنیم؟" to null
    }

    private fun capabilityReply(normalized: String): Pair<String, String?> {
        return when {
            normalized.contains("هدف") -> askGoalDetailsReply()
            normalized.contains("عادت") -> askHabitDetailsReply()
            else -> askTaskDetailsReply()
        }
    }

    private fun askGoalDetailsReply(): Pair<String, String?> =
        """
        بله، حتماً. برای ثبت هدف فقط این دو مورد را بگو:

        ۱. **عنوان هدف** چیست؟
        ۲. **تاریخ پایان** هدف چه روزی است؟ (مثلاً ۲۰ آذر ۱۴۰۵ یا «سه‌شنبه آینده»)
        """.trimIndent() to null

    private fun askTaskDetailsReply(): Pair<String, String?> =
        """
        بله، حتماً! برای ثبت فعالیت جدید، این موارد را بگو:

        ۱. **عنوان کار یا فعالیت** چیست؟
        ۲. برای چه **روزی** و چه **ساعتی** ثبت شود؟ (مثلاً امروز ساعت ۱۸ یا فردا صبح)
        """.trimIndent() to null

    private fun askHabitDetailsReply(): Pair<String, String?> =
        """
        بله، با کمال میل! برای ساخت عادت جدید این دو مورد را بگو:

        ۱. **نام عادت** چیست؟ (مثلاً ۲۰ دقیقه مطالعه یا نوشیدن ۸ لیوان آب)
        ۲. **تکرار** آن چطور باشد؟ (**روزانه** یا **هفتگی**)
        """.trimIndent() to null

    private fun helpReply(): Pair<String, String?> =
        """
        من دستیار هوشمند **همراه تک1** هستم؛ می‌توانی درباره برنامه‌ریزی یا هر موضوع دیگری از من بپرسی یا مستقیم دستور بدهی:

        • «یک هدف جدید تا یک ماه آینده بساز»
        • «افزودن کار مرور لغات ساعت ۱۸»
        • «ساخت عادت مطالعه شبانه»
        • «تقسیم آخرین هدف»
        • «برای امروز یه برنامه سبک بچین»
        • «یه گزارش از عملکرد این هفته‌ام بده»
        """.trimIndent() to "GUIDE"

    private suspend fun createGoalFromCommand(
        original: String,
        normalized: String,
        today: Long
    ): Pair<String, String?> {
        var title = original
            .replace(Regex("^(ساخت|ایجاد|افزودن|ثبت)\\s*هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("(برام|برای من|لطفا|لطفاً|میخوام|می‌خواهم|یک|یه)\\s*"), " ")
            .replace(Regex("(ثبت کن|بساز|اضافه کن|ایجاد کن)"), " ")
            .trim()

        var endDay = today + 30
        if (normalized.contains("دو هفته")) {
            endDay = today + 14
            title = title.replace(Regex("تا\\s*دو\\s*هفته\\s*(آینده|دیگه)?"), "").trim()
        } else if (normalized.contains("هفته")) {
            endDay = today + 7
            title = title.replace(Regex("تا\\s*(یک|یه)?\\s*هفته\\s*(آینده|دیگه)?"), "").trim()
        } else if (normalized.contains("ماه")) {
            endDay = today + 30
            title = title.replace(Regex("تا\\s*(یک|یه)?\\s*ماه\\s*(آینده|دیگه)?"), "").trim()
        } else if (normalized.contains("روز")) {
            val match = Regex("(\\d+)\\s*روز").find(normalized)
            val days = match?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 365) ?: 14
            endDay = today + days
            title = title.replace(Regex("تا\\s*[۰-۹0-9]+\\s*روز\\s*(آینده|دیگه)?"), "").trim()
        } else {
            val jalaliOffset = tryParsePersianDateOffset(normalized, today)
            if (jalaliOffset != null) {
                endDay = today + jalaliOffset
                title = title.replace(Regex("تا\\s*.*$"), "").trim()
            }
        }

        title = title.replace(Regex("^هدف\\s*"), "").trim()

        if (title.isBlank() || title.length < 2) {
            return askGoalDetailsReply()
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
        return "هدف **«$title»** با موفقیت ثبت شد (شناسه ${PersianTextUtils.formatInt(goalId.toInt())}، تاریخ پایان: $endLabel).\nاگر بخواهی می‌توانم همین هدف را به کارهای کوچک و قابل انجام تقسیم کنم." to "GOAL_CREATED"
    }

    private suspend fun createHabitFromCommand(
        original: String,
        normalized: String,
        today: Long
    ): Pair<String, String?> {
        val title = original
            .replace(Regex("^(ساخت|ایجاد|افزودن|ثبت)\\s*عادت\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^عادت\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("(کمکم کن|یه|یک|برام|بسازم|بساز|ثبت کن)"), " ")
            .replace("جدید", "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (title.isBlank() || title.length < 2) {
            return askHabitDetailsReply()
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
        val freqLabel = if (freq == "WEEKLY") "هفتگی" else "روزانه"
        return "عادت $freqLabel **«$title»** با موفقیت ساخته و در بخش عادت‌ها ذخیره شد." to "HABIT_CREATED"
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
            .replace(Regex("^(افزودن|اضافه کردن|ایجاد|ساخت|ثبت)\\s*(کار|فعالیت)\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^(کار|فعالیت)\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("ساعت\\s*[۰-۹0-9]{1,2}(?:[:：][۰-۹0-9]{1,2})?"), "")
            .replace("به برنامه‌م", "")
            .replace("به برنامه‌ام", "")
            .replace("برای فردا", "")
            .replace("برای امروز", "")
            .replace("فردا", "")
            .replace("امروز", "")
            .replace("اضافه کن", "")
            .replace("ثبت کن", "")
            .replace(Regex("^(یه|یک)\\s*(کار|فعالیت)\\s*(جدید)?"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (title.isBlank() || title.length < 2) {
            return askTaskDetailsReply()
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
        return "فعالیت **«$title»** برای $dateLabel$timeText با موفقیت در برنامه ثبت شد." to "TASK_CREATED"
    }

    private suspend fun splitGoalIntoSubtasks(normalized: String, today: Long): Pair<String, String?> {
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        if (goals.isEmpty()) {
            return "هنوز هدفی ثبت نشده است. اگر عنوان هدف و تاریخ پایانش را بگویی، اول برایت ثبتش می‌کنم و بعد به کارهای کوچک تقسیمش می‌کنیم." to null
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

        return "هدف **«${targetGoal.title}»** به ۴ فعالیت مرحله‌ای در روزهای آینده تقسیم و به هدف متصل شد:\n" +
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

    private suspend fun buildSuggestedSchedule(today: Long, normalized: String): Pair<String, String?> {
        val isWeekly = normalized.contains("هفته")
        val tasks = repository.getActivitiesForDayOnce(today).filter { !it.isCompleted }
            .sortedWith(compareByDescending<ActivityTaskEntity> { it.priority }.thenBy { it.startTimeMinutes ?: Int.MAX_VALUE })
        val habits = repository.getHabitsOnce().filter { it.status == "ACTIVE" }
        val routines = repository.getRoutinesOnce().filter { it.isActive }

        if (tasks.isEmpty() && habits.isEmpty() && routines.isEmpty()) {
            return if (isWeekly) {
                """
                برای چیدن یک برنامه هفتگی سبک و قابل انجام، پیشنهاد می‌کنم این ساختار ساده را دنبال کنیم:

                • **شنبه تا دوشنبه:** تمرکز روی ۱ تا ۲ کار اصلی و مهم (حداکثر ۹۰ دقیقه تمرکز عمیق)
                • **سه‌شنبه و چهارشنبه:** پیگیری عادت‌های روزانه و کارهای نیمه‌تمام
                • **پنج‌شنبه و جمعه:** مرور عملکرد هفته و استراحت ذهن

                اگر دوست داری کار یا هدف خاصی را به این هفته اضافه کنی، عنوانش را بگو تا در تقویمت ثبت کنم.
                """.trimIndent() to "SCHEDULE"
            } else {
                """
                برای امروز هنوز کاری ثبت نشده، اما یک برنامه سبک و قابل انجام می‌تواند این‌طور باشد:

                • **صبح:** انتخاب ۱ اولویت مهم روز (۲۰ تا ۳۰ دقیقه شروع بدون حواس‌پرتی)
                • **بعدازظهر:** انجام یک کار سبک یا مرور کارهای شخصی
                • **شب:** ۱۵ دقیقه جمع‌بندی و آماده‌سازی برای فردا

                اگر می‌خواهی یکی از این کارها را الان ثبت کنم، فقط عنوان و ساعتش را بگو!
                """.trimIndent() to "SCHEDULE"
            }
        }

        val header = if (isWeekly) {
            "پیشنهاد برنامه قابل انجام برای این هفته (شروع از ${JalaliCalendar.formatEpochDayWithWeekday(today)}):"
        } else {
            "پیشنهاد برنامه هوشمند امروز (${JalaliCalendar.formatEpochDayWithWeekday(today)}):"
        }
        val sb = StringBuilder("$header\n\n")
        if (routines.isNotEmpty()) {
            sb.append("• **روتین‌ها:**\n")
            routines.forEach {
                sb.append("  - ${PersianTextUtils.formatTime(it.executionHour, it.executionMinute)}: ${it.title}\n")
            }
        }
        if (tasks.isNotEmpty()) {
            sb.append("• **اولویت‌بندی فعالیت‌ها:**\n")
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
            sb.append("• **عادت‌های فعال:**\n")
            habits.forEach { h ->
                sb.append("  - ${h.title} (زنجیره فعلی: ${PersianTextUtils.formatInt(h.currentStreak)} روز)\n")
            }
        }
        return sb.toString().trim() to "SCHEDULE"
    }

    private suspend fun buildDailySummary(today: Long, normalized: String): Pair<String, String?> {
        val isWeekly = normalized.contains("هفته")
        val allActivities = repository.getAllActivitiesOnce()
        val todayTasks = allActivities.filter { it.dateEpochDay == today }
        val doneToday = todayTasks.count { it.isCompleted }
        val weekTasks = allActivities.filter { it.dateEpochDay in (today - 6)..today }
        val doneWeek = weekTasks.count { it.isCompleted }
        val activeGoals = repository.getGoalsOnce().count { it.status == "ACTIVE" }
        val completedGoals = repository.getGoalsOnce().count { it.status == "COMPLETED" }
        val activeHabits = repository.getHabitsOnce().count { it.status == "ACTIVE" }

        val rate = if (isWeekly) {
            if (weekTasks.isEmpty()) 0 else (doneWeek * 100) / weekTasks.size
        } else {
            if (todayTasks.isEmpty()) 0 else (doneToday * 100) / todayTasks.size
        }

        return if (isWeekly) {
            """
            **گزارش عملکرد این هفته** (تا ${JalaliCalendar.epochDayToJalali(today).formatFull(true)}):
            • فعالیت‌های ۷ روز اخیر: ${PersianTextUtils.formatInt(doneWeek)} از ${PersianTextUtils.formatInt(weekTasks.size)} انجام شده (${PersianTextUtils.formatInt(rate)}٪)
            • عادت‌های فعال: ${PersianTextUtils.formatInt(activeHabits)} مورد
            • هدف‌های فعال: ${PersianTextUtils.formatInt(activeGoals)} مورد | تکمیل‌شده: ${PersianTextUtils.formatInt(completedGoals)} مورد
            """.trimIndent() to "SUMMARY"
        } else {
            """
            **خلاصه پیشرفت امروز** (${JalaliCalendar.epochDayToJalali(today).formatFull(true)}):
            • فعالیت‌های امروز: ${PersianTextUtils.formatInt(doneToday)} از ${PersianTextUtils.formatInt(todayTasks.size)} انجام شده (${PersianTextUtils.formatInt(rate)}٪)
            • عادت‌های فعال: ${PersianTextUtils.formatInt(activeHabits)} مورد
            • هدف‌های فعال: ${PersianTextUtils.formatInt(activeGoals)} مورد | تکمیل‌شده: ${PersianTextUtils.formatInt(completedGoals)} مورد
            """.trimIndent() to "SUMMARY"
        }
    }

    private fun tryParsePersianDateOffset(normalized: String, today: Long): Long? {
        val months = mapOf(
            "فروردین" to 1, "اردیبهشت" to 2, "خرداد" to 3,
            "تیر" to 4, "مرداد" to 5, "شهریور" to 6,
            "مهر" to 7, "آبان" to 8, "آذر" to 9,
            "دی" to 10, "بهمن" to 11, "اسفند" to 12
        )
        val match = Regex("(\\d{1,2})\\s+(فروردین|اردیبهشت|خرداد|تیر|مرداد|شهریور|مهر|آبان|آذر|دی|بهمن|اسفند)(?:\\s+(\\d{4}))?").find(normalized)
        if (match != null) {
            val day = match.groupValues[1].toIntOrNull()?.coerceIn(1, 31) ?: return null
            val month = months[match.groupValues[2]] ?: return null
            val todayJalali = JalaliCalendar.epochDayToJalali(today)
            val year = match.groupValues[3].toIntOrNull() ?: if (month < todayJalali.month) todayJalali.year + 1 else todayJalali.year
            val targetCal = java.util.Calendar.getInstance()
            val (gy, gm, gd) = JalaliCalendar.jalaliToGregorian(year, month, day.coerceAtMost(JalaliCalendar.daysInJalaliMonth(year, month)))
            targetCal.set(gy, gm - 1, gd, 0, 0, 0)
            val targetEpoch = JalaliCalendar.calendarToEpochDay(targetCal)
            return (targetEpoch - today).coerceAtLeast(1L)
        }
        return null
    }

    private fun fallbackRuleReply(userName: String?): Pair<String, String?> {
        val name = resolveDisplayName(userName)
        val prefix = if (name != null) "$name عزیز، " else ""
        return "${prefix}متوجه منظورت شدم، اما برای پاسخ دقیق‌تر اگر سؤال مشخصی داری بگو یا اگر می‌خواهی **هدف، کار، یا عادت** جدیدی در برنامه‌ات ثبت کنم، عنوانش را بنویس تا سریع انجام دهم." to null
    }
}
