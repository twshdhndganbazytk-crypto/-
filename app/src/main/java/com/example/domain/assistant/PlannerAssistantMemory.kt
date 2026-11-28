package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.repository.PlannerRepository
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

class PlannerAssistantMemory(
    private val repository: PlannerRepository
) : AssistantMemory {

    override suspend fun recordUserMessageIfPending(userMessage: String) {
        val trimmed = userMessage.trim()
        if (trimmed.isBlank()) return
        val recent = repository.getRecentAssistantMessagesOnce(1)
        val latest = recent.lastOrNull()
        if (latest == null || !latest.isFromUser || latest.text != trimmed) {
            repository.addAssistantMessage(
                AssistantMessageEntity(
                    text = trimmed,
                    isFromUser = true
                )
            )
        }
    }

    override suspend fun retrieve(userMessage: String, userName: String?): MemoryContext {
        val today = JalaliCalendar.todayEpochDay()
        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(today)

        val goals = repository.getGoalsOnce()
        val allActivities = repository.getAllActivitiesOnce()
        val habits = repository.getHabitsOnce()
        val routines = repository.getRoutinesOnce()

        val goalsSummary = if (goals.isEmpty()) {
            "هیچ هدفی هنوز ثبت نشده است."
        } else {
            goals.joinToString("\n") { g ->
                val endLabel = g.endEpochDay?.let { JalaliCalendar.epochDayToJalali(it).formatShort(true) } ?: "بدون مهلت"
                "- [شناسه: ${g.id}] «${g.title}» | پیشرفت: ${g.progress}% | وضعیت: ${g.status} | پایان: $endLabel"
            }
        }

        val todayTasks = allActivities.filter { it.dateEpochDay == today }
        val todayTasksSummary = if (todayTasks.isEmpty()) {
            "هیچ کاری برای امروز ثبت نشده است."
        } else {
            todayTasks.joinToString("\n") { t ->
                val time = t.startTimeMinutes?.let { PersianTextUtils.formatTimeFromMinutes(it) } ?: "بدون ساعت مشخص"
                val status = if (t.isCompleted) "انجام شده ✓" else "در انتظار انجام"
                "- [شناسه: ${t.id}] «${t.title}» | ساعت: $time | اولویت: ${t.priority} | وضعیت: $status"
            }
        }

        val upcomingTasks = allActivities.filter { it.dateEpochDay > today && !it.isCompleted }.take(8)
        val upcomingTasksSummary = if (upcomingTasks.isEmpty()) {
            "کار آینده‌ای ثبت نشده است."
        } else {
            upcomingTasks.joinToString("\n") { t ->
                val dateLabel = JalaliCalendar.epochDayToJalali(t.dateEpochDay).formatShort(true)
                "- [شناسه: ${t.id}] «${t.title}» | تاریخ: $dateLabel"
            }
        }

        val habitsSummary = if (habits.isEmpty()) {
            "هیچ عادتی هنوز تعریف نشده است."
        } else {
            habits.joinToString("\n") { h ->
                "- [شناسه: ${h.id}] «${h.title}» | تکرار: ${h.frequencyType} | زنجیره فعلی: ${h.currentStreak} روز | بهترین: ${h.bestStreak} روز"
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

        val snapshot = """
            تاریخ امروز: $todayJalali
            نام کاربر: ${userName?.takeIf { it.isNotBlank() } ?: "کاربر گرامی"}

            اهداف ثبت‌شده:
            $goalsSummary

            کارهای امروز:
            $todayTasksSummary

            کارهای آینده:
            $upcomingTasksSummary

            عادت‌ها:
            $habitsSummary

            روتین‌ها:
            $routinesSummary
        """.trimIndent()

        val recentMessages = repository.getRecentAssistantMessagesOnce(10)
            .filterNot { it.isFromUser && it.text == userMessage.trim() }
            .takeLast(8)

        return MemoryContext(
            userName = userName,
            todayJalali = todayJalali,
            recentConversation = recentMessages,
            appSnapshotSummary = snapshot
        )
    }

    override suspend fun save(
        userMessage: String,
        answer: String,
        actionTag: String?
    ): AssistantMessageEntity {
        recordUserMessageIfPending(userMessage)
        val assistantMsg = AssistantMessageEntity(
            text = answer,
            isFromUser = false,
            actionTag = actionTag
        )
        repository.addAssistantMessage(assistantMsg)
        return assistantMsg
    }
}
