package com.example.notifications

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.utilities.JalaliCalendar
import java.util.concurrent.TimeUnit

class ReminderScheduler(private val context: Context) {
    private val workManager = WorkManager.getInstance(context)

    fun scheduleOneTimeReminder(
        uniqueTag: String,
        notificationId: Int,
        title: String,
        message: String,
        epochDay: Long,
        hour: Int,
        minute: Int
    ): String {
        val triggerMillis = JalaliCalendar.millisAtDateAndTime(epochDay, hour, minute)
        val delayMillis = (triggerMillis - System.currentTimeMillis()).coerceAtLeast(10_000L)

        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    ReminderWorker.KEY_TITLE to title,
                    ReminderWorker.KEY_MESSAGE to message,
                    ReminderWorker.KEY_NOTIFICATION_ID to notificationId
                )
            )
            .addTag(uniqueTag)
            .build()

        workManager.enqueueUniqueWork(uniqueTag, ExistingWorkPolicy.REPLACE, request)
        return request.id.toString()
    }

    fun scheduleDailyReminder(
        uniqueTag: String,
        notificationId: Int,
        title: String,
        message: String,
        hour: Int,
        minute: Int
    ): String {
        val today = JalaliCalendar.todayEpochDay()
        var triggerMillis = JalaliCalendar.millisAtDateAndTime(today, hour, minute)
        if (triggerMillis <= System.currentTimeMillis()) {
            triggerMillis = JalaliCalendar.millisAtDateAndTime(today + 1, hour, minute)
        }
        val initialDelay = (triggerMillis - System.currentTimeMillis()).coerceAtLeast(10_000L)

        val request = PeriodicWorkRequestBuilder<ReminderWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    ReminderWorker.KEY_TITLE to title,
                    ReminderWorker.KEY_MESSAGE to message,
                    ReminderWorker.KEY_NOTIFICATION_ID to notificationId
                )
            )
            .addTag(uniqueTag)
            .build()

        workManager.enqueueUniquePeriodicWork(
            uniqueTag,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
        return request.id.toString()
    }

    fun cancelReminder(uniqueTag: String) {
        workManager.cancelUniqueWork(uniqueTag)
        workManager.cancelAllWorkByTag(uniqueTag)
    }

    fun sendImmediateTestNotification() {
        NotificationHelper.showReminderNotification(
            context = context,
            notificationId = 9999,
            title = "یادآور آزمایشی همراه تک1",
            body = "سیستم اعلان‌های محلی با موفقیت فعال است و سر ساعت یادآورها را نمایش می‌دهد."
        )
    }

    fun scheduleReviewReminder(delayMillis: Long) {
        val uniqueTag = "review_reminder_one_hour"
        val request = OneTimeWorkRequestBuilder<ReviewReminderWorker>()
            .setInitialDelay(delayMillis.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            .addTag(uniqueTag)
            .build()

        workManager.enqueueUniqueWork(uniqueTag, ExistingWorkPolicy.KEEP, request)
    }
}
