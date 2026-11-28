package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.domain.GeminiAssistantEngine
import com.example.domain.OfflineAssistantEngine
import com.example.notifications.NotificationHelper
import com.example.notifications.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class PlanYarApplication : Application() {
    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val repository: PlannerRepository by lazy { PlannerRepository(database) }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(this) }
    val reminderScheduler: ReminderScheduler by lazy { ReminderScheduler(this) }
    val offlineAssistantEngine: OfflineAssistantEngine by lazy { OfflineAssistantEngine(repository) }
    val assistantEngine: GeminiAssistantEngine by lazy {
        GeminiAssistantEngine(repository, offlineAssistantEngine)
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createNotificationChannel(this)
        CoroutineScope(Dispatchers.IO).launch {
            repository.ensureDefaultCategories()
        }
    }
}
