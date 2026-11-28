package com.example.navigation

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.components.FeedbackToastCard
import com.example.components.GradientAddFab
import com.example.components.PlanYarBottomNavigation
import com.example.components.PlanYarDrawerSheet
import com.example.components.QuickCreateBottomSheet
import com.example.components.ReviewDialog
import com.example.features.activities.ActivitiesScreen
import com.example.features.activities.ActivityFormScreen
import com.example.features.assistant.AssistantScreen
import com.example.features.drawer.AboutAndGuideScreen
import com.example.features.drawer.CategoriesScreen
import com.example.features.drawer.SettingsScreen
import com.example.features.drawer.ThemeCustomizationScreen
import com.example.features.goals.GoalDetailScreen
import com.example.features.goals.GoalFormScreen
import com.example.features.goals.GoalsScreen
import com.example.features.habits.HabitFormScreen
import com.example.features.habits.HabitsScreen
import com.example.features.onboarding.OnboardingScreen
import com.example.features.routines.RoutinesScreen
import com.example.features.stats.StatisticsScreen
import com.example.features.today.TodayScreen
import com.example.notifications.NotificationHelper
import com.example.presentation.ActionFeedback
import com.example.presentation.PlannerUiState
import com.example.presentation.PlannerViewModel
import com.example.ui.theme.DarkBackground
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun PlanYarApp(
    viewModel: PlannerViewModel,
    state: PlannerUiState,
    onExitApp: () -> Unit
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var currentTab by remember { mutableStateOf(MainTab.TODAY) }
    var showQuickCreateSheet by remember { mutableStateOf(false) }
    var activeToast by remember { mutableStateOf<ActionFeedback?>(null) }
    var pendingGoalIdForActivity by remember { mutableStateOf<Long?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { }
    )

    LaunchedEffect(Unit) {
        viewModel.feedback.collect { event ->
            activeToast = event
        }
    }

    LaunchedEffect(activeToast) {
        if (activeToast != null) {
            delay(3200L)
            activeToast = null
        }
    }

    // Request POST_NOTIFICATIONS smoothly once onboarding is complete on Android 13+
    LaunchedEffect(state.preferences.onboardingCompleted) {
        if (state.preferences.onboardingCompleted &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !NotificationHelper.hasNotificationPermission(context)
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // In-app review fallback: 60 minutes after first launch if review dialog hasn't been shown yet
    LaunchedEffect(state.preferences.firstLaunchTimestamp, state.preferences.reviewDialogShown) {
        val firstLaunch = state.preferences.firstLaunchTimestamp
        if (firstLaunch > 0 && !state.preferences.reviewDialogShown) {
            val now = System.currentTimeMillis()
            val elapsed = now - firstLaunch
            val oneHour = 60 * 60 * 1000L
            if (elapsed >= oneHour) {
                viewModel.setShowReviewDialog(true)
            }
        }
    }

    val showReview by viewModel.showReviewDialog.collectAsStateWithLifecycle()

    if (state.isLoading) {
        Box(modifier = Modifier.fillMaxSize().background(DarkBackground))
        return
    }

    val startRoute = if (state.preferences.onboardingCompleted) Routes.MAIN else Routes.ONBOARDING

    Box(modifier = Modifier.fillMaxSize().background(DarkBackground)) {
        NavHost(
            navController = navController,
            startDestination = startRoute
        ) {
            composable(Routes.ONBOARDING) {
                OnboardingScreen(
                    onFinishWithProfile = { fullName ->
                        viewModel.updateProfile(fullName, "کاربر فعال همراه تک1")
                        viewModel.completeOnboarding()
                        navController.navigate(Routes.MAIN) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    }
                )
            }

            composable(Routes.MAIN) {
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    drawerContent = {
                        PlanYarDrawerSheet(
                            userName = state.preferences.userName,
                            userBio = state.preferences.userBio,
                            onClose = { scope.launch { drawerState.close() } },
                            onUpdateProfile = { name, bio -> viewModel.updateProfile(name, bio) },
                            onOpenRoutines = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.ROUTINES)
                            },
                            onOpenAssistant = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.ASSISTANT)
                            },
                            onOpenStats = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.STATISTICS)
                            },
                            onOpenCategories = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.CATEGORIES)
                            },
                            onOpenThemeCustomization = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.THEME_CUSTOMIZATION)
                            },
                            onOpenGuide = {
                                scope.launch { drawerState.close() }
                                viewModel.reopenOnboarding()
                                navController.navigate(Routes.ONBOARDING) {
                                    popUpTo(Routes.MAIN) { inclusive = true }
                                }
                            },
                            onOpenAbout = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.ABOUT)
                            },
                            onOpenSettings = {
                                scope.launch { drawerState.close() }
                                navController.navigate(Routes.SETTINGS)
                            },
                            onExitApp = onExitApp
                        )
                    }
                ) {
                    Scaffold(
                        containerColor = DarkBackground,
                        bottomBar = {
                            PlanYarBottomNavigation(
                                currentTab = currentTab,
                                usePersianDigits = state.preferences.usePersianDigits,
                                onSelectTab = { currentTab = it },
                                onAssistantClick = { navController.navigate(Routes.ASSISTANT) }
                            )
                        }
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = innerPadding.calculateBottomPadding())
                        ) {
                            when (currentTab) {
                                MainTab.TODAY -> TodayScreen(
                                    state = state,
                                    onMenuClick = { scope.launch { drawerState.open() } },
                                    onSelectDay = { viewModel.selectDay(it) },
                                    onToggleActivity = { viewModel.toggleActivityComplete(it) },
                                    onEditActivity = { id ->
                                        pendingGoalIdForActivity = null
                                        navController.navigate(Routes.activityForm(activityId = id))
                                    },
                                    onToggleHabitToday = { hId ->
                                        viewModel.toggleHabitForDay(hId, state.selectedEpochDay)
                                    },
                                    onOpenRoutines = { navController.navigate(Routes.ROUTINES) },
                                    onOpenGoalDetail = { gId -> navController.navigate(Routes.goalDetail(gId)) },
                                    onAdvanceCoachStep = { total -> viewModel.advanceCoachStep(total) },
                                    onDismissCoachTour = { viewModel.dismissCoachTour() }
                                )

                                MainTab.ACTIVITIES -> ActivitiesScreen(
                                    state = state,
                                    onMenuClick = { scope.launch { drawerState.open() } },
                                    onToggleComplete = { viewModel.toggleActivityComplete(it) },
                                    onToggleArchive = { viewModel.toggleActivityArchive(it) },
                                    onEditActivity = { id ->
                                        pendingGoalIdForActivity = null
                                        navController.navigate(Routes.activityForm(activityId = id))
                                    },
                                    onDeleteActivity = { viewModel.deleteActivity(it) }
                                )

                                MainTab.HABITS -> HabitsScreen(
                                    state = state,
                                    onMenuClick = { scope.launch { drawerState.open() } },
                                    onToggleHabitForDay = { hId, day -> viewModel.toggleHabitForDay(hId, day) },
                                    onUpdateHabitStatus = { h, st -> viewModel.updateHabitStatus(h, st) },
                                    onEditHabit = { id -> navController.navigate(Routes.habitForm(id)) },
                                    onDeleteHabit = { id -> viewModel.deleteHabit(id) }
                                )

                                MainTab.GOALS -> GoalsScreen(
                                    state = state,
                                    onMenuClick = { scope.launch { drawerState.open() } },
                                    onOpenGoalDetail = { id -> navController.navigate(Routes.goalDetail(id)) },
                                    onEditGoal = { id -> navController.navigate(Routes.goalForm(id)) },
                                    onDeleteGoal = { id -> viewModel.deleteGoal(id) }
                                )
                            }

                            // Floating gradient + button at bottom-end (left in RTL, matching screenshots!)
                            GradientAddFab(
                                onClick = {
                                    when (currentTab) {
                                        MainTab.TODAY -> showQuickCreateSheet = true
                                        MainTab.ACTIVITIES -> {
                                            pendingGoalIdForActivity = null
                                            navController.navigate(Routes.activityForm(epochDay = state.selectedEpochDay))
                                        }
                                        MainTab.HABITS -> navController.navigate(Routes.habitForm())
                                        MainTab.GOALS -> navController.navigate(Routes.goalForm())
                                    }
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 18.dp, bottom = 18.dp)
                            )
                        }
                    }
                }
            }

            composable(
                route = Routes.GOAL_FORM,
                arguments = listOf(navArgument("goalId") { type = NavType.LongType; defaultValue = -1L })
            ) { backStack ->
                val goalIdArg = backStack.arguments?.getLong("goalId") ?: -1L
                val existing = if (goalIdArg > 0) state.goals.firstOrNull { it.id == goalIdArg } else null
                GoalFormScreen(
                    existingGoal = existing,
                    categories = state.categories,
                    usePersianDigits = state.preferences.usePersianDigits,
                    onSave = { id, title, desc, catId, startDay, endDay, status, progress, prio, remOn, remH, remM ->
                        viewModel.saveGoal(
                            goalId = id,
                            title = title,
                            description = desc,
                            categoryId = catId,
                            startEpochDay = startDay,
                            endEpochDay = endDay,
                            status = status,
                            progress = progress,
                            priority = prio,
                            reminderEnabled = remOn,
                            reminderHour = remH,
                            reminderMinute = remM,
                            onSaved = { navController.popBackStack() }
                        )
                    },
                    onCancel = { navController.popBackStack() }
                )
            }

            composable(
                route = Routes.GOAL_DETAIL,
                arguments = listOf(navArgument("goalId") { type = NavType.LongType })
            ) { backStack ->
                val goalId = backStack.arguments?.getLong("goalId") ?: -1L
                val goal = state.goals.firstOrNull { it.id == goalId }
                val cat = goal?.categoryId?.let { cId -> state.categories.firstOrNull { it.id == cId } }
                val linked = state.activities.filter { it.goalId == goalId && !it.isArchived }
                GoalDetailScreen(
                    goal = goal,
                    category = cat,
                    linkedActivities = linked,
                    usePersianDigits = state.preferences.usePersianDigits,
                    onBack = { navController.popBackStack() },
                    onEdit = { id -> navController.navigate(Routes.goalForm(id)) },
                    onDelete = { id -> viewModel.deleteGoal(id) },
                    onUpdateProgress = { g, p -> viewModel.updateGoalProgress(g, p) },
                    onUpdateStatus = { g, s -> viewModel.updateGoalStatus(g, s) },
                    onToggleLinkedActivity = { act -> viewModel.toggleActivityComplete(act) },
                    onAddLinkedActivity = { gId ->
                        pendingGoalIdForActivity = gId
                        navController.navigate(Routes.activityForm(epochDay = state.selectedEpochDay))
                    }
                )
            }

            composable(
                route = Routes.HABIT_FORM,
                arguments = listOf(navArgument("habitId") { type = NavType.LongType; defaultValue = -1L })
            ) { backStack ->
                val habitIdArg = backStack.arguments?.getLong("habitId") ?: -1L
                val existing = if (habitIdArg > 0) state.habits.firstOrNull { it.id == habitIdArg } else null
                HabitFormScreen(
                    existingHabit = existing,
                    categories = state.categories,
                    usePersianDigits = state.preferences.usePersianDigits,
                    onSave = { id, title, desc, catId, freq, daysPerWeek, startDay, status, remOn, remH, remM ->
                        viewModel.saveHabit(
                            habitId = id,
                            title = title,
                            description = desc,
                            categoryId = catId,
                            frequencyType = freq,
                            targetDaysPerWeek = daysPerWeek,
                            startEpochDay = startDay,
                            status = status,
                            reminderEnabled = remOn,
                            reminderHour = remH,
                            reminderMinute = remM,
                            onSaved = { navController.popBackStack() }
                        )
                    },
                    onCancel = { navController.popBackStack() }
                )
            }

            composable(
                route = Routes.ACTIVITY_FORM,
                arguments = listOf(
                    navArgument("activityId") { type = NavType.LongType; defaultValue = -1L },
                    navArgument("epochDay") { type = NavType.LongType; defaultValue = -1L }
                )
            ) { backStack ->
                val actIdArg = backStack.arguments?.getLong("activityId") ?: -1L
                val epochArg = backStack.arguments?.getLong("epochDay") ?: -1L
                val existing = if (actIdArg > 0) state.activities.firstOrNull { it.id == actIdArg } else null
                val initDay = if (epochArg > 0) epochArg else state.selectedEpochDay
                ActivityFormScreen(
                    existingActivity = existing,
                    initialEpochDay = initDay,
                    initialGoalId = pendingGoalIdForActivity,
                    categories = state.categories,
                    goals = state.goals,
                    usePersianDigits = state.preferences.usePersianDigits,
                    onSave = { id, title, desc, catId, goalId, day, startMin, dur, prio, remOn, remH, remM ->
                        viewModel.saveActivity(
                            activityId = id,
                            title = title,
                            description = desc,
                            categoryId = catId,
                            goalId = goalId,
                            dateEpochDay = day,
                            startTimeMinutes = startMin,
                            durationMinutes = dur,
                            priority = prio,
                            reminderEnabled = remOn,
                            reminderHour = remH,
                            reminderMinute = remM,
                            onSaved = {
                                pendingGoalIdForActivity = null
                                navController.popBackStack()
                            }
                        )
                    },
                    onCancel = {
                        pendingGoalIdForActivity = null
                        navController.popBackStack()
                    }
                )
            }

            composable(Routes.ROUTINES) {
                RoutinesScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSaveRoutine = { rId, title, desc, h, m, rem, steps ->
                        viewModel.saveRoutine(rId, title, desc, h, m, rem, steps) {}
                    },
                    onAddStep = { rId, sTitle, dur, idx -> viewModel.addStepToRoutine(rId, sTitle, dur, idx) },
                    onDeleteStep = { sId -> viewModel.deleteRoutineStep(sId) },
                    onToggleStepToday = { step -> viewModel.toggleRoutineStepToday(step) },
                    onDeleteRoutine = { rId -> viewModel.deleteRoutine(rId) }
                )
            }

            composable(Routes.STATISTICS) {
                StatisticsScreen(
                    state = state,
                    onBack = { navController.popBackStack() }
                )
            }

            composable(Routes.ASSISTANT) {
                AssistantScreen(
                    messages = state.assistantMessages,
                    isThinking = state.isAssistantThinking,
                    onSendMessage = { viewModel.sendAssistantMessage(it) },
                    onClearHistory = { viewModel.clearAssistantHistory() },
                    onBack = { navController.popBackStack() }
                )
            }

            composable(Routes.CATEGORIES) {
                CategoriesScreen(
                    categories = state.categories,
                    onSaveCategory = { name, colorHex, editing -> viewModel.saveCategory(name, colorHex, editing) },
                    onDeleteCategory = { viewModel.deleteCategory(it) },
                    onBack = { navController.popBackStack() }
                )
            }

            composable(Routes.THEME_CUSTOMIZATION) {
                ThemeCustomizationScreen(
                    selectedKey = state.preferences.accentThemeKey,
                    onSelectPreset = { viewModel.selectAccentTheme(it) },
                    onBack = { navController.popBackStack() }
                )
            }

            composable(Routes.SETTINGS) {
                SettingsScreen(
                    preferences = state.preferences,
                    onSetNotifications = { viewModel.setNotificationsEnabled(it) },
                    onSetDailySummary = { en, h, m -> viewModel.setDailySummaryReminder(en, h, m) },
                    onSetPersianDigits = { viewModel.setUsePersianDigits(it) },
                    onTestNotification = { viewModel.sendTestNotification() },
                    onResetCoachTour = {
                        viewModel.resetCoachTour()
                        navController.popBackStack()
                    },
                    onReopenOnboarding = {
                        viewModel.reopenOnboarding()
                        navController.navigate(Routes.ONBOARDING) {
                            popUpTo(Routes.MAIN) { inclusive = true }
                        }
                    },
                    onClearAllData = { viewModel.clearAllLocalData() },
                    onBack = { navController.popBackStack() }
                )
            }

            composable(Routes.ABOUT) {
                AboutAndGuideScreen(
                    onReopenOnboarding = {
                        viewModel.reopenOnboarding()
                        navController.navigate(Routes.ONBOARDING) {
                            popUpTo(Routes.MAIN) { inclusive = true }
                        }
                    },
                    onBack = { navController.popBackStack() }
                )
            }
        }

        // Quick Create Picker Sheet from Today's + FAB
        if (showQuickCreateSheet) {
            QuickCreateBottomSheet(
                onCreateActivity = {
                    showQuickCreateSheet = false
                    pendingGoalIdForActivity = null
                    navController.navigate(Routes.activityForm(epochDay = state.selectedEpochDay))
                },
                onCreateHabit = {
                    showQuickCreateSheet = false
                    navController.navigate(Routes.habitForm())
                },
                onCreateGoal = {
                    showQuickCreateSheet = false
                    navController.navigate(Routes.goalForm())
                },
                onCreateRoutine = {
                    showQuickCreateSheet = false
                    navController.navigate(Routes.ROUTINES)
                },
                onDismiss = { showQuickCreateSheet = false }
            )
        }

        // Floating feedback toast matching reference screenshot
        AnimatedVisibility(
            visible = activeToast != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 110.dp)
        ) {
            activeToast?.let { toast ->
                when (toast) {
                    is ActionFeedback.Success -> FeedbackToastCard(
                        message = toast.message,
                        isError = false,
                        onDismiss = { activeToast = null }
                    )
                    is ActionFeedback.Error -> FeedbackToastCard(
                        message = toast.message,
                        isError = true,
                        onDismiss = { activeToast = null }
                    )
                }
            }
        }

        // In-app review dialog
        if (showReview) {
            ReviewDialog(onDismiss = { viewModel.setShowReviewDialog(false) })
        }
    }
}
