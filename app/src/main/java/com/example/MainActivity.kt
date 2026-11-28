package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.navigation.PlanYarApp
import com.example.presentation.PlannerViewModel
import com.example.ui.theme.AccentThemePreset
import com.example.ui.theme.PlanYarTheme
import com.example.utilities.configureAppCheck

class MainActivity : ComponentActivity() {
    private val viewModel: PlannerViewModel by viewModels {
        PlannerViewModel.factory(application as PlanYarApplication)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        if (intent?.getBooleanExtra("SHOW_REVIEW_DIALOG", false) == true) {
            viewModel.setShowReviewDialog(true)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val accentPreset = AccentThemePreset.fromKey(uiState.preferences.accentThemeKey)
            PlanYarTheme(accentPreset = accentPreset) {
                PlanYarApp(
                    viewModel = viewModel,
                    state = uiState,
                    onExitApp = { finish() }
                )
            }
        }
    }
}
