package com.example.data.repository

import com.example.data.local.AppDatabase
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.HabitLogEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.utilities.JalaliCalendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class PlannerRepository(private val db: AppDatabase) {
    private val categoryDao = db.categoryDao()
    private val goalDao = db.goalDao()
    private val habitDao = db.habitDao()
    private val habitLogDao = db.habitLogDao()
    private val activityDao = db.activityDao()
    private val routineDao = db.routineDao()
    private val routineStepDao = db.routineStepDao()
    private val reminderDao = db.reminderDao()
    private val assistantDao = db.assistantMessageDao()

    val categories: Flow<List<CategoryEntity>> = categoryDao.observeAll()
    val goals: Flow<List<GoalEntity>> = goalDao.observeAll()
    val habits: Flow<List<HabitEntity>> = habitDao.observeAll()
    val habitLogs: Flow<List<HabitLogEntity>> = habitLogDao.observeAll()
    val activities: Flow<List<ActivityTaskEntity>> = activityDao.observeAll()
    val routines: Flow<List<RoutineEntity>> = routineDao.observeAll()
    val routineSteps: Flow<List<RoutineStepEntity>> = routineStepDao.observeAll()
    val reminders: Flow<List<ReminderEntity>> = reminderDao.observeAll()
    val assistantMessages: Flow<List<AssistantMessageEntity>> = assistantDao.observeAll()

    suspend fun ensureDefaultCategories() {
        if (categoryDao.getAllOnce().isEmpty()) {
            categoryDao.insertAll(AppDatabase.defaultCategories)
        }
    }

    // Categories
    suspend fun saveCategory(category: CategoryEntity): Long = categoryDao.insert(category)
    suspend fun updateCategory(category: CategoryEntity) = categoryDao.update(category)
    suspend fun deleteCategory(category: CategoryEntity) = categoryDao.delete(category)

    // Goals
    suspend fun saveGoal(goal: GoalEntity): Long = goalDao.insert(goal)
    suspend fun updateGoal(goal: GoalEntity) = goalDao.update(goal)
    suspend fun deleteGoal(id: Long) {
        reminderDao.deleteForTarget("GOAL", id)
        goalDao.deleteById(id)
    }

    suspend fun getGoalById(id: Long): GoalEntity? = goalDao.getByIdOnce(id)
    suspend fun getGoalsOnce(): List<GoalEntity> = goalDao.getAllOnce()

    suspend fun recalculateGoalProgressFromTasks(goalId: Long) {
        val goal = goalDao.getByIdOnce(goalId) ?: return
        val linkedTasks = activityDao.getByGoalOnce(goalId)
        if (linkedTasks.isNotEmpty()) {
            val doneCount = linkedTasks.count { it.isCompleted }
            val pct = (doneCount * 100) / linkedTasks.size
            val newStatus = when {
                pct == 100 -> "COMPLETED"
                goal.status == "COMPLETED" && pct < 100 -> "ACTIVE"
                else -> goal.status
            }
            goalDao.update(
                goal.copy(
                    progress = pct,
                    status = newStatus,
                    completedAt = if (newStatus == "COMPLETED") System.currentTimeMillis() else null
                )
            )
        }
    }

    // Habits & Streaks
    suspend fun saveHabit(habit: HabitEntity): Long = habitDao.insert(habit)
    suspend fun updateHabit(habit: HabitEntity) = habitDao.update(habit)
    suspend fun deleteHabit(id: Long) {
        reminderDao.deleteForTarget("HABIT", id)
        habitDao.deleteById(id)
    }

    suspend fun getHabitById(id: Long): HabitEntity? = habitDao.getByIdOnce(id)
    suspend fun getHabitsOnce(): List<HabitEntity> = habitDao.getAllOnce()

    suspend fun toggleHabitCompletion(habitId: Long, epochDay: Long): Boolean {
        val existing = habitLogDao.getLogForDay(habitId, epochDay)
        val completedNow = if (existing == null) {
            habitLogDao.insert(HabitLogEntity(habitId = habitId, epochDay = epochDay, completed = true))
            true
        } else {
            habitLogDao.deleteForDay(habitId, epochDay)
            false
        }
        recomputeHabitStreak(habitId)
        return completedNow
    }

    private suspend fun recomputeHabitStreak(habitId: Long) {
        val habit = habitDao.getByIdOnce(habitId) ?: return
        val logs = habitLogDao.getLogsForHabit(habitId).filter { it.completed }
        val daySet = logs.map { it.epochDay }.toHashSet()
        val today = JalaliCalendar.todayEpochDay()

        var currentStreak = 0
        var cursor = if (daySet.contains(today)) today else today - 1
        while (daySet.contains(cursor)) {
            currentStreak++
            cursor--
        }

        // Compute best streak across sorted days
        val sorted = daySet.sorted()
        var best = 0
        var run = 0
        var prev: Long? = null
        for (d in sorted) {
            run = if (prev != null && d == prev + 1) run + 1 else 1
            if (run > best) best = run
            prev = d
        }
        val finalBest = maxOf(habit.bestStreak, best, currentStreak)
        val newStatus = if (habit.status == "NOT_STARTED" && daySet.isNotEmpty()) "ACTIVE" else habit.status
        habitDao.update(
            habit.copy(
                currentStreak = currentStreak,
                bestStreak = finalBest,
                status = newStatus
            )
        )
    }

    // Activities / Tasks
    suspend fun saveActivity(activity: ActivityTaskEntity): Long {
        val id = activityDao.insert(activity)
        activity.goalId?.let { recalculateGoalProgressFromTasks(it) }
        return id
    }

    suspend fun updateActivity(activity: ActivityTaskEntity) {
        activityDao.update(activity)
        activity.goalId?.let { recalculateGoalProgressFromTasks(it) }
    }

    suspend fun toggleActivityComplete(activity: ActivityTaskEntity) {
        val nowDone = !activity.isCompleted
        val updated = activity.copy(
            isCompleted = nowDone,
            completedAt = if (nowDone) System.currentTimeMillis() else null
        )
        activityDao.update(updated)
        updated.goalId?.let { recalculateGoalProgressFromTasks(it) }
    }

    suspend fun deleteActivity(activity: ActivityTaskEntity) {
        reminderDao.deleteForTarget("ACTIVITY", activity.id)
        activityDao.deleteById(activity.id)
        activity.goalId?.let { recalculateGoalProgressFromTasks(it) }
    }

    suspend fun getActivityById(id: Long): ActivityTaskEntity? = activityDao.getByIdOnce(id)
    suspend fun getActivitiesForDayOnce(epochDay: Long): List<ActivityTaskEntity> =
        activityDao.getForDayOnce(epochDay)
    suspend fun getAllActivitiesOnce(): List<ActivityTaskEntity> = activityDao.getAllOnce()

    // Routines
    suspend fun saveRoutine(routine: RoutineEntity): Long = routineDao.insert(routine)
    suspend fun updateRoutine(routine: RoutineEntity) = routineDao.update(routine)
    suspend fun deleteRoutine(id: Long) {
        reminderDao.deleteForTarget("ROUTINE", id)
        routineDao.deleteById(id)
    }

    suspend fun addRoutineStep(step: RoutineStepEntity): Long = routineStepDao.insert(step)
    suspend fun deleteRoutineStep(stepId: Long) = routineStepDao.deleteById(stepId)

    suspend fun toggleRoutineStepToday(step: RoutineStepEntity, todayEpochDay: Long) {
        val isDoneToday = step.completedEpochDay == todayEpochDay
        routineStepDao.update(
            step.copy(completedEpochDay = if (isDoneToday) null else todayEpochDay)
        )
        val routine = routineDao.getByIdOnce(step.routineId) ?: return
        val allSteps = routineStepDao.getByRoutineOnce(step.routineId)
        val allDone = allSteps.isNotEmpty() && allSteps.all { it.completedEpochDay == todayEpochDay }
        if (allDone && routine.lastCompletedEpochDay != todayEpochDay) {
            routineDao.update(
                routine.copy(
                    lastCompletedEpochDay = todayEpochDay,
                    completionCount = routine.completionCount + 1
                )
            )
        } else if (!allDone && routine.lastCompletedEpochDay == todayEpochDay) {
            routineDao.update(
                routine.copy(
                    lastCompletedEpochDay = null,
                    completionCount = (routine.completionCount - 1).coerceAtLeast(0)
                )
            )
        }
    }

    suspend fun getRoutinesOnce(): List<RoutineEntity> = routineDao.getAllOnce()

    // Reminders
    suspend fun replaceReminderForTarget(reminder: ReminderEntity): Long {
        reminderDao.deleteForTarget(reminder.targetType, reminder.targetId)
        return reminderDao.insert(reminder)
    }

    suspend fun removeReminderForTarget(targetType: String, targetId: Long) {
        reminderDao.deleteForTarget(targetType, targetId)
    }

    suspend fun getRemindersForTarget(targetType: String, targetId: Long): List<ReminderEntity> =
        reminderDao.getForTarget(targetType, targetId)

    // Assistant Messages
    suspend fun addAssistantMessage(message: AssistantMessageEntity): Long =
        assistantDao.insert(message)

    suspend fun getRecentAssistantMessagesOnce(limit: Int = 10): List<AssistantMessageEntity> =
        assistantDao.getRecentOnce(limit).reversed()

    suspend fun clearAssistantMessages() = assistantDao.clearAll()

    // Reset all local data (user requested in settings)
    suspend fun clearAllLocalData() = withContext(Dispatchers.IO) {
        db.clearAllTables()
        categoryDao.insertAll(AppDatabase.defaultCategories)
    }
}
