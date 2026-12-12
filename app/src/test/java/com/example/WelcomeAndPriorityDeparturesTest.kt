package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IdelisDatabase
import com.example.data.local.OpenDataCacheManager
import com.example.data.local.PreferencesManager
import com.example.data.model.AppUpdateCheckFrequency
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.model.GtfsStop
import com.example.data.model.TrafficRefreshFrequency
import com.example.data.remote.GtfsDownloadService
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.IdelisExploreService
import com.example.data.remote.IdelisSiriService
import com.example.data.remote.IdelisWebScraperService
import com.example.data.repository.IdelisRepository
import com.example.ui.screens.TransitBoardScreen
import com.example.ui.screens.WelcomeScreen
import com.example.ui.screens.selectImportantDepartures
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.TransitBoardViewModel
import com.example.ui.viewmodel.WelcomeDownloadState
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.UnknownHostException
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WelcomeAndPriorityDeparturesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `PreferencesManager shows welcome only on fresh install and saves full stop snapshot`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("idelis_user_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = PreferencesManager(context)

        assertTrue(prefs.shouldShowWelcomeOnLaunch())
        prefs.setWelcomeCompleted(true)
        assertFalse(prefs.shouldShowWelcomeOnLaunch())

        context.getSharedPreferences("idelis_user_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val legacyPrefs = PreferencesManager(context).apply {
            saveLastGtfsSyncTimestamp(123456789L)
        }
        assertFalse(legacyPrefs.shouldShowWelcomeOnLaunch())

        val stop = GtfsStop(
            stopId = "WEB_Verdun",
            stopName = "Place de Verdun",
            stopDesc = "Arrêt réseau idelis.fr",
            parentStation = "Verdun",
            stopLat = 43.2971,
            stopLon = -0.3765
        )
        legacyPrefs.saveLastSelectedStop(stop)
        val restored = legacyPrefs.getLastSelectedStopSnapshot()
        assertNotNull(restored)
        assertEquals("WEB_Verdun", restored?.stopId)
        assertEquals("Place de Verdun", restored?.stopName)
        assertEquals("Verdun", restored?.parentStation)
    }

    @Test
    fun `OpenDataCacheManager departures snapshot recalculates remaining minutes and drops expired buses`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = OpenDataCacheManager(context)
        cache.clearAll()

        val stopId = "WEB_Bosquet_Snapshot_Test"
        val now = System.currentTimeMillis()
        val fiveMinutesAgo = now - 5 * 60_000L

        val deps = listOf(
            DepartureComparison(
                id = "expired",
                lineRef = "F",
                lineName = "Fébus",
                destinationName = "Gare de Pau",
                routeColorHex = "FFC107",
                routeTextColorHex = "111111",
                aimedDepartureTimeFormatted = "10:00",
                expectedDepartureTimeFormatted = "10:00",
                delayMinutes = 0,
                status = DepartureStatus.ON_TIME,
                isRealTime = true,
                minutesUntilDeparture = 2L,
                comparisonLabel = "À l'heure"
            ),
            DepartureComparison(
                id = "still_valid",
                lineRef = "T1",
                lineName = "Ligne T1",
                destinationName = "Université",
                routeColorHex = "009FE3",
                routeTextColorHex = "FFFFFF",
                aimedDepartureTimeFormatted = "10:15",
                expectedDepartureTimeFormatted = "10:15",
                delayMinutes = 0,
                status = DepartureStatus.ON_TIME,
                isRealTime = true,
                minutesUntilDeparture = 15L,
                comparisonLabel = "À l'heure"
            )
        )

        try {
            cache.saveDeparturesSnapshot(
                stopId = stopId,
                departures = deps,
                isStopNotServed = false,
                notServedMessage = null,
                isTheoreticalFallback = false,
                savedAtMs = fiveMinutesAgo
            )
            val loaded = cache.loadDeparturesSnapshot(stopId, maxAgeMs = 15 * 60_000L, nowMs = now)
            assertNotNull(loaded)
            assertEquals(1, loaded!!.departures.size)
            assertEquals("still_valid", loaded.departures.first().id)
            assertEquals(10L, loaded.departures.first().minutesUntilDeparture)
        } finally {
            cache.clearAll()
        }
    }

    @Test
    fun `selectImportantDepartures keeps earliest bus per line and direction and preserves chronological order`() {
        fun dep(id: String, line: String, dir: String, min: Long) = DepartureComparison(
            id = id,
            lineRef = line,
            lineName = "Ligne $line",
            destinationName = dir,
            routeColorHex = "FFC107",
            routeTextColorHex = "111111",
            aimedDepartureTimeFormatted = "12:0$min",
            expectedDepartureTimeFormatted = "12:0$min",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            minutesUntilDeparture = min,
            comparisonLabel = "À l'heure"
        )

        val busyStop = listOf(
            dep("f_gare_1", "F", "PAU Gare de Pau", 2),
            dep("t1_univ_1", "T1", "Université", 4),
            dep("f_gare_2", "F", "Gare de Pau Quai A", 12),
            dep("t2_jurancon_1", "T2", "Jurançon", 14),
            dep("f_hopital_1", "F", "Hôpital", 15),
            dep("t1_univ_2", "T1", "Université", 19),
            dep("t3_lescar_1", "T3", "Lescar", 22),
            dep("f_gare_3", "F", "Gare de Pau", 25),
            dep("t4_lalanne_1", "T4", "Lalanne", 28)
        )

        val essential = selectImportantDepartures(busyStop)
        assertTrue(essential.size >= 6)
        assertTrue(essential.size < busyStop.size)
        assertTrue(essential.any { it.id == "f_gare_1" })
        assertTrue(essential.any { it.id == "t1_univ_1" })
        assertTrue(essential.any { it.id == "t4_lalanne_1" })
        assertFalse(essential.any { it.id == "f_gare_3" })
    }

    @Test
    fun `WelcomeScreen displays progress and triggers continue action when ready`() {
        var continued = false
        composeTestRule.setContent {
            MyApplicationTheme {
                WelcomeScreen(
                    welcomeState = WelcomeDownloadState(
                        isRunning = false,
                        isCompleted = true,
                        hasPartialError = false,
                        progress = 1f,
                        currentStepText = "Tout est prêt !",
                        routesDone = true,
                        stopsDone = true,
                        gtfsDone = true,
                        departuresDone = true
                    ),
                    onContinue = { continued = true },
                    onSkip = {},
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("welcome_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_continue_button").assertIsDisplayed().performClick()
        assertTrue(continued)
    }

    @Test
    fun `TransitBoardScreen shows priority badge and expands busy departures via toggle button`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("idelis_user_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = PreferencesManager(context).apply {
            setUsageStatsEnabled(false)
            saveAppUpdateCheckFrequency(AppUpdateCheckFrequency.NEVER)
            saveTrafficRefreshFrequency(TrafficRefreshFrequency.NEVER)
            saveLastGtfsSyncTimestamp(System.currentTimeMillis())
        }
        val db = IdelisDatabase.getInstance(context)
        val cacheManager = OpenDataCacheManager(context)

        val busyHtml = """
            <div class="ligne-group">
                <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div></div>
                <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Gare de Pau - Arrêt: Bosquet</span></div></div>
                <div class="row">
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">2 min</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">14 min</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">26 min</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">38 min</div></div>
                </div>
            </div>
            <div class="ligne-group">
                <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/T1.png" alt="Ligne T1" /></div></div>
                <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Université - Arrêt: Bosquet</span></div></div>
                <div class="row">
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">5 min</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">18 min</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">31 min</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">44 min</div></div>
                </div>
            </div>
        """.trimIndent()

        val scraperClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = if (chain.request().url.toString().contains("idelis.fr")) busyHtml else "[]"
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(null))
                    .build()
            }
            .build()
        val failingSiriClient = OkHttpClient.Builder()
            .addInterceptor { throw UnknownHostException("offline-test") }
            .build()

        val prevIcons = IdelisRepository.globalLineIconsMap
        val prevRoutes = IdelisRepository.globalOfficialRoutesMap
        val prevStops = IdelisRepository.globalDownloadedStopsCache
        val prevServings = IdelisRepository.globalServingsByStopName

        val repo = IdelisRepository(
            database = db,
            appContext = context,
            preferencesManager = prefs,
            siriService = IdelisSiriService(okHttpClient = failingSiriClient),
            exploreService = IdelisExploreService(okHttpClient = scraperClient),
            gtfsDownloadService = GtfsDownloadService(db, scraperClient),
            webScraperService = IdelisWebScraperService(client = scraperClient)
        )
        val viewModel = TransitBoardViewModel(repo, prefs)

        try {
            val shadowLooper = shadowOf(Looper.getMainLooper())
            val deadline = System.currentTimeMillis() + 5_000L
            while (
                System.currentTimeMillis() < deadline &&
                (viewModel.uiState.value.departures.size < 8 ||
                    viewModel.uiState.value.isLoading ||
                    viewModel.uiState.value.isDeparturesLoading)
            ) {
                shadowLooper.idleFor(Duration.ofMillis(60))
                Thread.sleep(20L)
            }
            shadowLooper.idle()

            composeTestRule.setContent {
                MyApplicationTheme {
                    TransitBoardScreen(viewModel = viewModel)
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("priority_next_badge").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_all_departures_button").assertExists()
            composeTestRule.onNodeWithText("44min", substring = true).assertDoesNotExist()

            composeTestRule.onNodeWithTag("toggle_all_departures_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(viewModel.uiState.value.showAllDepartures)
            composeTestRule.onNodeWithText("44min", substring = true).assertExists()
        } finally {
            viewModel.onClearedForTesting()
            cacheManager.clearAll()
            GtfsScheduleIndex.resetForTesting()
            IdelisRepository.globalLineIconsMap = prevIcons
            IdelisRepository.globalLineIconsUpdatedAtMs = 0L
            IdelisRepository.globalOfficialRoutesMap = prevRoutes
            IdelisRepository.globalOfficialRoutesUpdatedAtMs = 0L
            IdelisRepository.globalDownloadedStopsCache = prevStops
            IdelisRepository.globalDownloadedStopsUpdatedAtMs = 0L
            IdelisRepository.globalServingsByStopName = prevServings
        }
    }
}
