package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.example.data.local.IdelisDatabase
import com.example.data.local.PreferencesManager
import com.example.data.model.PrimaryColorMode
import com.example.data.model.ThemeMode
import com.example.data.remote.AppUpdateNotifier
import com.example.data.remote.NotificationChannels
import com.example.data.remote.TrafficAlertNotifier
import com.example.data.repository.IdelisRepository
import com.example.ui.screens.TransitBoardScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.TransitBoardViewModel
import com.example.ui.viewmodel.TransitBoardViewModelFactory
import com.example.ui.widget.IdelisAppWidgetProvider

class MainActivity : ComponentActivity() {

    private val viewModel: TransitBoardViewModel by viewModels {
        val database = IdelisDatabase.getInstance(applicationContext)
        val prefs = PreferencesManager(applicationContext)
        val repository = IdelisRepository(database, applicationContext, prefs)
        TransitBoardViewModelFactory(repository, prefs)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationChannels.ensureAllChannels(applicationContext)
        enableEdgeToEdge()
        handleIntentExtras(intent)
        setContent {
            val themeConfigFlow = remember(viewModel) {
                viewModel.uiState
                    .map { it.themeMode to it.primaryColorMode }
                    .distinctUntilChanged()
            }
            val initialConfig = remember(viewModel) {
                val s = viewModel.uiState.value
                s.themeMode to s.primaryColorMode
            }
            val themeConfig by themeConfigFlow.collectAsStateWithLifecycle(initialValue = initialConfig)
            val systemDark = isSystemInDarkTheme()
            val effectiveDarkTheme = when (themeConfig.first) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> systemDark
            }
            val useDynamicColor = themeConfig.second == PrimaryColorMode.DYNAMIC

            MyApplicationTheme(
                darkTheme = effectiveDarkTheme,
                dynamicColor = useDynamicColor
            ) {
                TransitBoardScreen(
                    viewModel = viewModel,
                    effectiveDarkTheme = effectiveDarkTheme
                )
            }
        }
    }

    private var isInitialResume = true
    private var lastWidgetResumeRefreshMs = 0L

    override fun onStart() {
        super.onStart()
        viewModel.onAppForegrounded()
    }

    override fun onStop() {
        viewModel.onAppBackgrounded()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val now = System.currentTimeMillis()
        if (isInitialResume) {
            isInitialResume = false
            lastWidgetResumeRefreshMs = now
            return
        }
        // Rafraîchit les widgets uniquement lors d'une reprise ultérieure (espacée d'au moins 30s)
        if (now - lastWidgetResumeRefreshMs >= 30_000L) {
            lastWidgetResumeRefreshMs = now
            IdelisAppWidgetProvider.refreshAllWidgets(applicationContext, postSilentNotification = false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        val targetStopId = intent?.getStringExtra(IdelisAppWidgetProvider.EXTRA_STOP_ID)
        val targetStopName = intent?.getStringExtra(IdelisAppWidgetProvider.EXTRA_STOP_NAME)
        if (!targetStopId.isNullOrBlank()) {
            viewModel.selectStopById(targetStopId, targetStopName)
        }
        if (intent?.getBooleanExtra(AppUpdateNotifier.EXTRA_OPEN_UPDATE, false) == true) {
            viewModel.openUpdatePrompt()
        }
        if (intent?.getBooleanExtra(TrafficAlertNotifier.EXTRA_OPEN_TRAFFIC_INFO, false) == true) {
            viewModel.openTrafficInfoFromNotification()
        }
    }
}
