package com.example.domain.assistant

import android.util.Log
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

private const val TAG = "IntentDetectionEngine"

class IntentDetectionEngine(
    private val aiProvider: AiProvider = FirebaseAiProvider()
) {

    suspend fun detect(
        userMessage: String,
        lastAssistantText: String?,
        allowRemoteModel: Boolean
    ): DetectedIntent {
        val trimmed = userMessage.trim()
        val normalized = normalizeColloquial(PersianTextUtils.toEnglishDigits(trimmed))
        val lang = detectLanguage(trimmed)

        if (isPureGreeting(normalized)) {
            return DetectedIntent(
                intentType = "GREETING",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        // Check explicit scheduling constraints or explicit memory save requests
        detectMemoryCandidate(trimmed, normalized)?.let { (level, content) ->
            if (!hasPlannerActionCue(normalized)) {
                return DetectedIntent(
                    intentType = "MEMORY_ACTION",
                    requiresTool = true,
                    tool = "SAVE_MEMORY",
                    isSensitive = true,
                    detectedLanguage = lang,
                    memoryCandidateLevel = level,
                    memoryCandidateContent = content
                )
            }
        }

        if (isCapabilityQuestionWithoutDetails(normalized)) {
            return DetectedIntent(
                intentType = "PLANNING",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        val hasPendingForm = lastAssistantText != null && (
            lastAssistantText.contains("عنوان هدف") ||
                lastAssistantText.contains("عنوان کار") ||
                lastAssistantText.contains("عنوان فعالیت") ||
                lastAssistantText.contains("نام عادت") ||
                lastAssistantText.contains("چک‌پوینت صبحگاهی") ||
                lastAssistantText.contains("مرور پایان روز")
            )

        if (!hasPendingForm && !hasPlannerActionCue(normalized)) {
            return DetectedIntent(
                intentType = "GENERAL_CHAT",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        if (!allowRemoteModel || !aiProvider.isConfigured) {
            return detectLocal(trimmed, normalized, lastAssistantText, lang)
        }

        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay())
        return try {
            val prompt = """
                تحلیل دقیق نیت و استخراج پارامتر برای دستیار هوشمند (زبان فارسی و انگلیسی):
                تاریخ امروز: $todayJalali
                پیام قبلی دستیار: "${lastAssistantText ?: "ندارد"}"
                پیام کاربر (ممکن است محاوره‌ای یا دارای غلط املایی باشد): "$trimmed"

                قوانین:
                1. اگر کاربر فقط می‌پرسد می‌توانی هدف/کار/عادت ثبت کنی و هنوز عنوان مشخصی نداده، requiresTool=false و tool=NONE بگذار.
                2. اگر پیام درباره موضوعات عمومی، علمی، ورزشی، تغذیه، برنامه‌نویسی یا گفتگوی عادی است (مثل «برنامه تمرینی»، «نرم‌افزار کاربردی» یا «من برنامه‌ریزی روزانه را دوست دارم»)، requiresTool=false و tool=NONE بگذار.
                3. اگر در پیام قبلی از کاربر عنوان یا اطلاعات مرور صبحگاهی/شبانه خواسته شده و الان کاربر جزئیات را داده، ابزار متناسب را انتخاب کن.
                4. دستورات انگلیسی و فارسی هر دو پشتیبانی شوند؛ مثل:
                   - "Add exercise tomorrow at 8 AM." -> tool=CREATE_TASK, title="exercise", daysFromNow=1, time="08:00"
                   - "Move my unfinished tasks to tomorrow." -> tool=RESCHEDULE_PLAN, isSensitive=true
                   - "Show my highest priority tasks." -> tool=QUERY_HIGH_PRIORITY
                   - "Mark today's reading task as completed." -> tool=COMPLETE_TASK, title="reading"
                   - "مرور صبحگاهی" -> MORNING_REVIEW، "مرور شبانه" -> EVENING_REVIEW، "مرور هفتگی" -> WEEKLY_REVIEW
                   - "برنامه بلندمدت" -> LONG_TERM_PLAN، "اهداف عقب‌افتاده" -> CHECK_DELAYED_GOALS
                5. برای حذف کار/هدف/عادت یا جابجایی برنامه (DELETE_*, RESCHEDULE_PLAN, SAVE_MEMORY)، حتماً isSensitive=true بگذار.
                6. اگر کاربر ترجیح یا محدودیت زمانی شخصی برای ذخیره در حافظه گفت، memoryLevel و memoryContent را پر کن. اگر جستجو در حافظه خواست، tool=SEARCH_MEMORY و searchQuery را پر کن.
                7. زبان پاسخ را در language ('fa' یا 'en') مشخص کن.
            """.trimIndent()

            val jsonStr = aiProvider.detectStructuredIntent(prompt)
                ?: return detectLocal(trimmed, normalized, lastAssistantText, lang)

            val json = JSONObject(jsonStr)
            val requiresTool = json.optBoolean("requiresTool", false)
            val tool = json.optString("tool", "NONE").takeIf { it.isNotBlank() && it.uppercase() != "NONE" }
            val title = json.optString("title", "").trim()
            val isSensitive = json.optBoolean("isSensitive", false) ||
                (tool?.startsWith("DELETE_") == true || tool == "RESCHEDULE_PLAN" || tool == "SAVE_MEMORY")
            val detectedLang = json.optString("language", lang).ifBlank { lang }
            val memLevel = json.optString("memoryLevel", "").takeIf { it.isNotBlank() }
            val memContent = json.optString("memoryContent", "").takeIf { it.isNotBlank() }

            val isCreateWithoutTitle = tool in listOf("CREATE_GOAL", "CREATE_TASK", "CREATE_HABIT") && title.isBlank()
            val validTool = requiresTool && tool != null && !isCreateWithoutTitle

            DetectedIntent(
                intentType = json.optString("intentType", if (validTool) "PLANNING" else "GENERAL_CHAT"),
                requiresTool = validTool,
                tool = if (validTool) tool else null,
                parametersJson = jsonStr,
                isSensitive = isSensitive,
                detectedLanguage = detectedLang,
                memoryCandidateLevel = memLevel,
                memoryCandidateContent = memContent
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Remote intent failed, using local analyzer: ${e.message}")
            detectLocal(trimmed, normalized, lastAssistantText, lang)
        }
    }

    fun detectLocal(
        raw: String,
        normalizedInput: String = normalizeColloquial(PersianTextUtils.toEnglishDigits(raw.trim())),
        lastAssistantText: String? = null,
        lang: String = detectLanguage(raw)
    ): DetectedIntent {
        val s = normalizedInput
        val lower = s.lowercase()
        if (isPureGreeting(s)) return DetectedIntent("GREETING", false, null, detectedLanguage = lang)
        if (isCapabilityQuestionWithoutDetails(s)) return DetectedIntent("PLANNING", false, null, detectedLanguage = lang)

        if (!lastAssistantText.isNullOrBlank()) {
            when {
                lastAssistantText.contains("عنوان هدف") ->
                    return DetectedIntent("GOAL_ACTION", true, "CREATE_GOAL", detectedLanguage = lang)
                lastAssistantText.contains("عنوان کار") || lastAssistantText.contains("عنوان فعالیت") ->
                    return DetectedIntent("TASK_ACTION", true, "CREATE_TASK", detectedLanguage = lang)
                lastAssistantText.contains("نام عادت") ->
                    return DetectedIntent("HABIT_ACTION", true, "CREATE_HABIT", detectedLanguage = lang)
                lastAssistantText.contains("چک‌پوینت صبحگاهی") ->
                    return DetectedIntent("MORNING_REVIEW", true, "MORNING_REVIEW", detectedLanguage = lang)
                lastAssistantText.contains("مرور پایان روز") ->
                    return DetectedIntent("EVENING_REVIEW", true, "EVENING_REVIEW", detectedLanguage = lang)
            }
        }

        // Prevent non-planner domains (workout/diet/programming plans or casual planning chat) from triggering planner DB tools
        if (isNonAppPlannerDomainQuery(s, lower) && !hasExplicitAppWriteVerb(s, lower)) {
            return DetectedIntent("GENERAL_CHAT", false, null, detectedLanguage = lang)
        }

        return when {
            (s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")) && (containsPlannerNoun(s, "هدف") || lower.contains("goal")) ->
                DetectedIntent("GOAL_ACTION", true, "DELETE_GOAL", isSensitive = true, detectedLanguage = lang)
            (s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")) && (containsPlannerNoun(s, "عادت") || lower.contains("habit")) ->
                DetectedIntent("HABIT_ACTION", true, "DELETE_HABIT", isSensitive = true, detectedLanguage = lang)
            (s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")) && (containsAnyPlannerNoun(s) || lower.contains("task")) ->
                DetectedIntent("TASK_ACTION", true, "DELETE_TASK", isSensitive = true, detectedLanguage = lang)

            s.contains("مرور صبح") || s.contains("چک‌پوینت صبح") || lower.contains("morning review") || lower.contains("morning checkpoint") ->
                DetectedIntent("MORNING_REVIEW", true, "MORNING_REVIEW", detectedLanguage = lang)
            s.contains("مرور شب") || s.contains("گزارش پایان روز") || s.contains("مرور پایان روز") || lower.contains("evening review") || lower.contains("daily review") ->
                DetectedIntent("EVENING_REVIEW", true, "EVENING_REVIEW", detectedLanguage = lang)
            s.contains("مرور هفت") || (s.contains("گزارش") && (s.contains("هفته") || s.contains("عملکرد"))) || lower.contains("weekly review") || lower.contains("weekly report") ->
                DetectedIntent("WEEKLY_REVIEW", true, "WEEKLY_REVIEW", detectedLanguage = lang)

            (s.contains("اولویت") && (s.contains("بالا") || s.contains("مهم"))) ||
                lower.contains("highest priority") || lower.contains("high priority") || lower.contains("priority tasks") ->
                DetectedIntent("TASK_ACTION", true, "QUERY_HIGH_PRIORITY", detectedLanguage = lang)

            (s.contains("حافظه") && (s.contains("بگرد") || s.contains("جستجو") || s.contains("پیدا") || s.contains("چی یادت"))) ||
                lower.contains("search memory") || lower.contains("what do you remember") ->
                DetectedIntent("MEMORY_ACTION", true, "SEARCH_MEMORY", detectedLanguage = lang)

            (containsPlannerNoun(s, "هدف") && (s.contains("عقب") || s.contains("تأخیر") || s.contains("تاخیر"))) || lower.contains("delayed goal") ->
                DetectedIntent("GOAL_ACTION", true, "CHECK_DELAYED_GOALS", detectedLanguage = lang)

            s.contains("برنامه بلندمدت") || s.contains("برنامه بلند مدت") || lower.contains("long term plan") || lower.contains("long-term plan") ->
                DetectedIntent("PLANNING", true, "LONG_TERM_PLAN", detectedLanguage = lang)

            s.contains("جابجا") || s.contains("دوباره تنظیم") || s.contains("امروز وقت ندارم") ||
                ((s.contains("انتقال") || s.contains("منتقل")) && (containsAnyPlannerNoun(s) || s.contains("ناتمام") || s.contains("عقب"))) ||
                lower.contains("reschedule") || (lower.contains("move") && (lower.contains("unfinished") || lower.contains("tasks"))) ->
                DetectedIntent("PLANNING", true, "RESCHEDULE_PLAN", isSensitive = true, detectedLanguage = lang)

            (s.contains("ویرایش") || s.contains("تغییر ساعت") || s.contains("تغییر بده")) && (containsAnyPlannerNoun(s) || s.contains("ساعت")) || lower.contains("edit task") ->
                DetectedIntent("TASK_ACTION", true, "EDIT_TASK", detectedLanguage = lang)

            s.contains("تیک بزن") || s.contains("انجام دادم") || s.contains("انجام شد") ||
                (lower.contains("mark") && (lower.contains("completed") || lower.contains("done"))) ||
                (lower.contains("complete") && (lower.contains("task") || lower.contains("habit"))) ->
                if (containsPlannerNoun(s, "عادت") || lower.contains("habit")) DetectedIntent("HABIT_ACTION", true, "CHECK_HABIT", detectedLanguage = lang)
                else DetectedIntent("TASK_ACTION", true, "COMPLETE_TASK", detectedLanguage = lang)

            s.contains("تحلیل عادت") || s.contains("استمرار عادت") || s.contains("وضعیت عادت") || lower.contains("habit report") ->
                DetectedIntent("HABIT_ACTION", true, "HABIT_REPORT", detectedLanguage = lang)

            (s.contains("تقسیم") || s.contains("خرد کن") || s.contains("مراحل هدف")) && (containsPlannerNoun(s, "هدف") || s.contains("مراحل هدف") || s.contains("خرد کن")) || lower.contains("split goal") ->
                DetectedIntent("GOAL_ACTION", true, "SPLIT_GOAL", detectedLanguage = lang)

            hasSummaryQueryCue(s, lower) ->
                DetectedIntent("RECOMMENDATION_QUERY", true, "QUERY_SUMMARY", detectedLanguage = lang)

            s.contains("کارهای انجام نشده") || s.contains("کارهای باقیمانده") || s.contains("کارهای عقب") || s.contains("کارهای ناتمام") ||
                s.contains("انجام نشده") && containsAnyPlannerNoun(s) ||
                lower.contains("unfinished task") || lower.contains("unfinished") ->
                DetectedIntent("TASK_ACTION", true, "QUERY_UNFINISHED", detectedLanguage = lang)

            (s.contains("برنامه این هفته") || s.contains("برنامه هفتگی") || (s.contains("این هفته") && s.contains("بچین"))) || lower.contains("weekly plan") ->
                DetectedIntent("PLANNING", true, "WEEKLY_PLAN", detectedLanguage = lang)

            hasTaskCreationCue(s) ->
                DetectedIntent("TASK_ACTION", true, "CREATE_TASK", detectedLanguage = lang)

            s.startsWith("هدف") && (s.contains("جدید") || s.contains("بساز") || s.contains("ثبت")) ||
                s.contains("ساخت هدف") || s.contains("هدف جدید") || s.contains("ثبت هدف") || lower.contains("create goal") ->
                DetectedIntent("GOAL_ACTION", true, "CREATE_GOAL", detectedLanguage = lang)

            s.startsWith("عادت") && (s.contains("جدید") || s.contains("بساز") || s.contains("ثبت")) ||
                s.contains("ساخت عادت") || s.contains("عادت جدید") || s.contains("ثبت عادت") || lower.contains("create habit") ->
                DetectedIntent("HABIT_ACTION", true, "CREATE_HABIT", detectedLanguage = lang)

            hasDailyScheduleCue(s, lower) ->
                DetectedIntent("PLANNING", true, "DAILY_PLAN", detectedLanguage = lang)

            else -> DetectedIntent("GENERAL_CHAT", false, null, detectedLanguage = lang)
        }
    }

    fun isConfirmationYes(raw: String): Boolean {
        val clean = normalizeColloquial(raw).lowercase().trim()
        return clean in setOf(
            "تایید", "تأیید", "بله", "آره", "اره", "اوکی", "موافقم", "انجام بده", "حله", "باشه", "yes", "confirm", "ok"
        )
    }

    fun isConfirmationNo(raw: String): Boolean {
        val clean = normalizeColloquial(raw).lowercase().trim()
        return clean in setOf(
            "لغو", "نه", "خیر", "نکن", "انصراف", "بیخیال", "بی‌خیال", "کنسل", "no", "cancel"
        )
    }

    private fun detectMemoryCandidate(raw: String, normalized: String): Pair<String, String>? {
        val lower = normalized.lowercase()
        return when {
            (normalized.contains("می‌خوابم") || normalized.contains("میخوابم") || normalized.contains("بیدار میشم") ||
                normalized.contains("وقت آزادم") || normalized.contains("سر کارم")) &&
                raw.length in 10..140 -> "CONSTRAINT" to raw.trim()

            (normalized.contains("یادت باشه") || normalized.contains("در حافظه") || normalized.contains("به خاطر بسپار") ||
                normalized.contains("ترجیح میدم") || normalized.contains("ترجیح می‌دهم") ||
                lower.contains("remember that")) &&
                raw.length in 10..140 -> "PREFERENCE" to raw.trim()

            else -> null
        }
    }

    private fun normalizeColloquial(text: String): String {
        return text
            .replace("فراد", "فردا")
            .replace("صب ", "صبح ")
            .replace("برنامم", "برنامه‌ام")
            .replace("تایید", "تأیید")
            .replace("ي", "ی")
            .replace("ك", "ک")
    }

    private fun detectLanguage(text: String): String {
        val latinCount = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        val persianCount = text.count { it in '\u0600'..'\u06FF' }
        return if (latinCount > persianCount && persianCount < 3) "en" else "fa"
    }

    private fun isPureGreeting(s: String): Boolean {
        val clean = s.replace("!", "").replace("؟", "").replace(".", "").trim().lowercase()
        return clean in setOf(
            "سلام", "سلام خوبی", "سلام وقت بخیر", "درود", "صبح بخیر",
            "عصر بخیر", "شب بخیر", "خسته نباشی", "hi", "hello", "hey"
        )
    }

    private fun isCapabilityQuestionWithoutDetails(s: String): Boolean {
        val asksCapability = s.contains("میتونی") || s.contains("می‌تونی") ||
            s.contains("میتوانی") || s.contains("می‌توانی") ||
            s.contains("کمکم کن") || s.contains("کمک کن") ||
            s.lowercase().contains("can you")
        if (!asksCapability) return false
        return (containsPlannerNoun(s, "هدف") || containsPlannerNoun(s, "کار") ||
            containsPlannerNoun(s, "فعالیت") || containsPlannerNoun(s, "عادت") ||
            s.lowercase().contains("goal") || s.lowercase().contains("habit")) &&
            !s.contains("ساعت") && !s.contains("فردا")
    }

    private fun hasTaskCreationCue(s: String): Boolean {
        val lower = s.lowercase()
        return s.startsWith("کار ") || s.startsWith("کارِ ") || s.startsWith("فعالیت ") ||
            s.contains("قرار بده") || s.contains("افزودن کار") || s.contains("اضافه کردن کار") ||
            s.contains("کار جدید") || s.contains("فعالیت جدید") || s.contains("اضافه کن") ||
            s.contains("ثبت کار") || s.contains("ثبت فعالیت") ||
            s.contains("در برنامه‌ام") || s.contains("تو برنامه‌ام") ||
            lower.startsWith("add ") || lower.contains("add task") ||
            (lower.startsWith("schedule ") && !lower.contains("my day") && !lower.contains("week")) ||
            lower.contains("create task")
    }

    private fun hasDailyScheduleCue(s: String, lower: String): Boolean {
        if (isNonAppPlannerDomainQuery(s, lower) && !hasExplicitAppWriteVerb(s, lower)) {
            return false
        }
        val dailyPlanPhrases = listOf(
            "برنامه امروز", "برنامه فردا", "برنامه سبک", "برنامه قابل انجام",
            "برنامه ساختاریافته", "زمان‌بندی امروز", "زمان‌بندی فردا",
            "برنامه روزانه بچین", "برنامه روزانه تنظیم", "یک برنامه روزانه تنظیم",
            "یه برنامه روزانه تنظیم", "برنامه روزانه برام", "برنامه روزانه بساز"
        )
        return dailyPlanPhrases.any { s.contains(it) } ||
            ((s.contains("بچین") || s.contains("زمان‌بندی")) && (s.contains("امروز") || s.contains("فردا") || s.contains("برنامه"))) ||
            lower.contains("daily plan") || lower.contains("plan my day") || lower.contains("schedule my day")
    }

    private fun hasSummaryQueryCue(s: String, lower: String): Boolean {
        val hasReportNoun = s.contains("خلاصه عملکرد") || s.contains("گزارش عملکرد") ||
            s.contains("خلاصه پیشرفت") || s.contains("وضعیت امروز") ||
            s.contains("عملکرد امروز") || s.contains("پیشرفت امروز") ||
            ((s.contains("خلاصه") || s.contains("عملکرد") || s.contains("پیشرفت")) &&
                (s.contains("پیشنهاد") || s.contains("امروز") || s.contains("هفته") || containsAnyPlannerNoun(s)))
        return hasReportNoun || lower.contains("daily summary") || lower.contains("progress summary")
    }

    private fun isNonAppPlannerDomainQuery(s: String, lower: String): Boolean {
        val nonPlannerTopics = listOf(
            "برنامه تمرینی", "برنامه ورزشی", "برنامه غذایی", "برنامه رژیم",
            "برنامه درسی", "برنامه‌نویسی", "برنامه نویسی", "نرم‌افزار کاربردی",
            "نرم افزار کاربردی", "دوست دارم", "چی را دوست دارم", "چیزی را دوست دارم"
        )
        return nonPlannerTopics.any { s.contains(it) || lower.contains(it) }
    }

    private fun hasExplicitAppWriteVerb(s: String, lower: String): Boolean =
        s.contains("در برنامه‌ام") || s.contains("تو برنامه‌ام") ||
            s.contains("ثبت کن") || s.contains("اضافه کن") ||
            s.contains("قرار بده") || lower.contains("in my planner")

    private fun containsToken(text: String, token: String): Boolean {
        val regex = Regex("""(?:^|[\s،.!؟?:؛«»()\[\]"'])${Regex.escape(token)}(?:$|[\s،.!؟?:؛«»()\[\]"'])""")
        return regex.containsMatchIn(text)
    }

    private fun containsPlannerNoun(s: String, noun: String): Boolean = when (noun) {
        "هدف" -> listOf("هدف", "هدفم", "هدفی", "هدف‌ها", "هدف‌های", "هدفها", "اهداف").any { containsToken(s, it) }
        "کار" -> listOf("کار", "کاری", "کارم", "کارها", "کارهای", "کارهایم", "وظیفه", "وظیفه‌ای", "وظایف").any { containsToken(s, it) }
        "فعالیت" -> listOf("فعالیت", "فعالیتی", "فعالیت‌ها", "فعالیت‌های").any { containsToken(s, it) }
        "عادت" -> listOf("عادت", "عادتی", "عادت‌ها", "عادت‌های", "عادت‌هایم").any { containsToken(s, it) }
        else -> containsToken(s, noun)
    }

    private fun containsAnyPlannerNoun(s: String): Boolean =
        containsPlannerNoun(s, "هدف") ||
            containsPlannerNoun(s, "کار") ||
            containsPlannerNoun(s, "فعالیت") ||
            containsPlannerNoun(s, "عادت") ||
            containsToken(s, "روتین") ||
            containsToken(s, "برنامه‌ام") ||
            containsToken(s, "برنامم")

    private fun hasPlannerActionCue(s: String): Boolean {
        val lower = s.lowercase()
        if (isNonAppPlannerDomainQuery(s, lower) && !hasExplicitAppWriteVerb(s, lower)) {
            return false
        }
        if (containsAnyPlannerNoun(s)) return true

        val explicitPhrases = listOf(
            "تقسیم آخرین", "خرد کن", "مراحل هدف", "خلاصه عملکرد", "خلاصه پیشرفت", "گزارش عملکرد",
            "انجام نشده", "باقیمانده", "عقب‌افتاده", "عقب افتاده", "ناتمام",
            "زمان‌بندی", "بچین", "دوباره تنظیم", "جابجا", "منتقل",
            "مرور صبح", "مرور شب", "مرور هفت", "چک‌پوینت صبح", "مرور پایان روز",
            "برنامه امروز", "برنامه فردا", "برنامه سبک", "برنامه قابل انجام",
            "برنامه روزانه", "برنامه این هفته", "برنامه هفتگی", "برنامه بلندمدت",
            "اولویت بالا", "در حافظه", "یادت باشه", "چیزهایی یادت", "چی یادت",
            "اضافه کن", "ثبت کن", "قرار بده", "تیک بزن", "انجام دادم", "انجام شد",
            "goal", "task", "habit", "daily plan", "weekly plan", "long term plan", "long-term plan",
            "reschedule", "unfinished", "highest priority", "high priority", "morning review",
            "evening review", "weekly review", "search memory", "what do you remember",
            "add ", "create task", "create goal", "create habit", "delete ", "edit task", "mark "
        )
        return explicitPhrases.any { lower.contains(it) }
    }
}
