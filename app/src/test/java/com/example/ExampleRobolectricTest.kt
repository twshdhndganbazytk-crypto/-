package com.example

import android.content.Context
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.data.repository.PlannerRepository
import com.example.domain.OfflineAssistantEngine
import com.example.domain.assistant.AssistantModel
import com.example.domain.assistant.AssistantPromptInput
import com.example.domain.assistant.DetectedIntent
import com.example.domain.assistant.GPTResponseEngine
import com.example.domain.assistant.PlannerAssistantMemory
import com.example.domain.assistant.PlannerAssistantTools
import com.example.features.onboarding.OnboardingScreen
import com.example.ui.theme.PlanYarTheme
import com.example.utilities.JalaliCalendar
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: PlannerRepository
    private lateinit var assistantEngine: OfflineAssistantEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlannerRepository(db)
        assistantEngine = OfflineAssistantEngine(repository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun appName_matchesLocalizedPersianTitle() {
        val appName = context.getString(R.string.app_name)
        assertEquals("همراه تک1", appName)
    }

    @Test
    fun goalCrud_andLinkedActivityProgressSync() = runTest {
        repository.ensureDefaultCategories()
        val today = JalaliCalendar.todayEpochDay()

        val goalId = repository.saveGoal(
            GoalEntity(
                title = "یادگیری جت‌پک کامپوز",
                startEpochDay = today,
                endEpochDay = today + 30,
                status = "ACTIVE",
                priority = 3
            )
        )
        assertTrue(goalId > 0)

        val t1Id = repository.saveActivity(
            ActivityTaskEntity(title = "مطالعه مستندات", goalId = goalId, dateEpochDay = today)
        )
        val t2Id = repository.saveActivity(
            ActivityTaskEntity(title = "ساخت نمونه اولیه", goalId = goalId, dateEpochDay = today)
        )

        val t1 = repository.getActivityById(t1Id)!!
        repository.toggleActivityComplete(t1)

        var goal = repository.getGoalById(goalId)!!
        assertEquals(50, goal.progress)
        assertEquals("ACTIVE", goal.status)

        val t2 = repository.getActivityById(t2Id)!!
        repository.toggleActivityComplete(t2)

        goal = repository.getGoalById(goalId)!!
        assertEquals(100, goal.progress)
        assertEquals("COMPLETED", goal.status)

        repository.deleteGoal(goalId)
        assertNull(repository.getGoalById(goalId))
    }

    @Test
    fun habitCompletion_calculatesStreakAndPersists() = runTest {
        val today = JalaliCalendar.todayEpochDay()
        val habitId = repository.saveHabit(
            HabitEntity(
                title = "نوشیدن آب",
                frequencyType = "DAILY",
                startEpochDay = today - 2,
                status = "ACTIVE"
            )
        )

        assertTrue(repository.toggleHabitCompletion(habitId, today - 2))
        assertTrue(repository.toggleHabitCompletion(habitId, today - 1))
        assertTrue(repository.toggleHabitCompletion(habitId, today))

        val habit = repository.getHabitById(habitId)!!
        assertEquals(3, habit.currentStreak)
        assertEquals(3, habit.bestStreak)

        // Uncheck today -> streak becomes 2
        val stillDone = repository.toggleHabitCompletion(habitId, today)
        assertEquals(false, stillDone)
        assertEquals(2, repository.getHabitById(habitId)!!.currentStreak)
    }

    @Test
    fun routineSteps_trackDailyCompletion() = runTest {
        val today = JalaliCalendar.todayEpochDay()
        val routineId = repository.saveRoutine(
            RoutineEntity(title = "روتین صبحگاهی", executionHour = 7, executionMinute = 0)
        )
        val step1Id = repository.addRoutineStep(
            RoutineStepEntity(routineId = routineId, title = "نرمش", orderIndex = 0)
        )
        val step2Id = repository.addRoutineStep(
            RoutineStepEntity(routineId = routineId, title = "صبحانه سالم", orderIndex = 1)
        )

        val steps = db.routineStepDao().getByRoutineOnce(routineId)
        assertEquals(2, steps.size)

        repository.toggleRoutineStepToday(steps[0].copy(id = step1Id), today)
        assertEquals(0, repository.getRoutinesOnce().first().completionCount)

        repository.toggleRoutineStepToday(steps[1].copy(id = step2Id), today)
        val updatedRoutine = repository.getRoutinesOnce().first()
        assertEquals(today, updatedRoutine.lastCompletedEpochDay)
        assertEquals(1, updatedRoutine.completionCount)
    }

    @Test
    fun offlineAssistantEngine_executesLocalDatabaseCommands() = runTest {
        val goalReply = assistantEngine.processUserMessage("ساخت هدف یادگیری زبان تا یک ماه آینده")
        assertEquals("GOAL_CREATED", goalReply.actionTag)
        assertEquals(1, repository.getGoalsOnce().size)

        val taskReply = assistantEngine.processUserMessage("افزودن کار مرور لغات ساعت ۱۸")
        assertEquals("TASK_CREATED", taskReply.actionTag)
        val todayActivities = repository.getActivitiesForDayOnce(JalaliCalendar.todayEpochDay())
        assertEquals(1, todayActivities.size)
        assertEquals(18 * 60, todayActivities.first().startTimeMinutes)

        val habitReply = assistantEngine.processUserMessage("ساخت عادت مطالعه شبانه")
        assertEquals("HABIT_CREATED", habitReply.actionTag)
        assertEquals(1, repository.getHabitsOnce().size)

        val splitReply = assistantEngine.processUserMessage("تقسیم آخرین هدف")
        assertEquals("GOAL_SPLIT", splitReply.actionTag)
        val allActivities = db.activityDao().getByGoalOnce(repository.getGoalsOnce().first().id)
        assertEquals(4, allActivities.size)

        val scheduleReply = assistantEngine.processUserMessage("پیشنهاد برنامه روزانه")
        assertEquals("SCHEDULE", scheduleReply.actionTag)
        assertNotNull(scheduleReply.text)

        val summaryReply = assistantEngine.processUserMessage("خلاصه پیشرفت")
        assertEquals("SUMMARY", summaryReply.actionTag)
    }

    @Test
    fun onboardingScreen_enforcesRtlLayoutDirection() {
        var detectedDirection: LayoutDirection? = null

        composeTestRule.setContent {
            PlanYarTheme {
                detectedDirection = LocalLayoutDirection.current
                OnboardingScreen(onFinishWithProfile = {})
            }
        }

        composeTestRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, detectedDirection)
    }

    @Test
    fun gptResponseEngine_executesFullSevenStepPipeline() = runTest {
        var capturedPrompt: AssistantPromptInput? = null
        val fakeModel = object : AssistantModel {
            override suspend fun detectIntent(userMessage: String): DetectedIntent {
                return if (userMessage.contains("بساز")) {
                    DetectedIntent(
                        intentType = "DATABASE_ACTION",
                        requiresTool = true,
                        tool = "CREATE_GOAL",
                        parametersJson = """{"title":"یادگیری کاتلین","daysFromNow":14,"priority":3}"""
                    )
                } else {
                    DetectedIntent(intentType = "CHAT", requiresTool = false, tool = null)
                }
            }

            override suspend fun generate(prompt: AssistantPromptInput): String {
                capturedPrompt = prompt
                val toolSummary = prompt.toolResult?.summaryText
                return if (toolSummary != null) {
                    "  $toolSummary  "
                } else {
                    "پاسخ دقیق به: ${prompt.question}"
                }
            }

            override suspend fun validate(answer: String, prompt: AssistantPromptInput): String {
                return answer.trim()
            }
        }

        val engine = GPTResponseEngine(
            model = fakeModel,
            memory = PlannerAssistantMemory(repository),
            tools = PlannerAssistantTools(repository)
        )

        val goalMsg = engine.process("یک هدف یادگیری کاتلین بساز", userName = "علی")
        assertEquals("GOAL_CREATED", goalMsg.actionTag)
        assertEquals(1, repository.getGoalsOnce().size)
        assertEquals("یادگیری کاتلین", repository.getGoalsOnce().first().title)
        assertNotNull(capturedPrompt)
        assertEquals(
            "پاسخ دقیق، مرتبط، شفاف و به زبان کاربر بده. اطلاعات نامطمئن را قطعی اعلام نکن.",
            capturedPrompt?.instructions
        )

        val chatMsg = engine.process("الان چه هدف‌هایی دارم؟", userName = "علی")
        assertNull(chatMsg.actionTag)
        assertTrue(capturedPrompt?.context?.appSnapshotSummary?.contains("یادگیری کاتلین") == true)
        assertTrue(capturedPrompt?.context?.recentConversation?.isNotEmpty() == true)
        assertEquals("پاسخ دقیق به: الان چه هدف‌هایی دارم؟", chatMsg.text)
    }
}
