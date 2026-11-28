package com.example.presentation

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.HabitLogEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.data.preferences.UserPreferences
import com.example.utilities.JalaliCalendar

data class PlannerUiState(
    val isLoading: Boolean = true,
    val isAssistantThinking: Boolean = false,
    val preferences: UserPreferences = UserPreferences(),
    val selectedEpochDay: Long = JalaliCalendar.todayEpochDay(),
    val categories: List<CategoryEntity> = emptyList(),
    val goals: List<GoalEntity> = emptyList(),
    val habits: List<HabitEntity> = emptyList(),
    val habitLogs: List<HabitLogEntity> = emptyList(),
    val activities: List<ActivityTaskEntity> = emptyList(),
    val routines: List<RoutineEntity> = emptyList(),
    val routineSteps: List<RoutineStepEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
    val assistantMessages: List<AssistantMessageEntity> = emptyList()
)

sealed interface ActionFeedback {
    data class Success(val message: String) : ActionFeedback
    data class Error(val message: String) : ActionFeedback
}
