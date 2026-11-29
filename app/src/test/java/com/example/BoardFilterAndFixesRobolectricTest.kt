package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IdelisDatabase
import com.example.data.local.PreferencesManager
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.model.GtfsStop
import com.example.data.model.GtfsTheoreticalDeparture
import com.example.data.local.OpenDataCacheManager
import com.example.data.model.AppUpdateCheckFrequency
import com.example.data.model.TrafficRefreshFrequency
import com.example.data.remote.GtfsDownloadService
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.IdelisExploreService
import com.example.data.remote.IdelisSiriService
import com.example.data.remote.IdelisWebScraperService
import com.example.data.repository.IdelisRepository
import com.example.ui.components.IdelisDepartureRow
import com.example.ui.screens.TransitBoardScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.TransitBoardViewModel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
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
class BoardFilterAndFixesRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun multiLineStopMonitoringHtml(): String = """
        <div class="ligne-group">
            <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div></div>
            <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Gare de Pau - Arrêt: Pôle Bosquet</span></div></div>
            <div class="row"><div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">4 min</div></div></div>
        </div>
        <div class="ligne-group">
            <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/T1.png" alt="Ligne T1" /></div></div>
            <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Cité Multimédia - Arrêt: Pôle Bosquet</span></div></div>
            <div class="row"><div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">9 min</div></div></div>
        </div>
    """.trimIndent()

    @Test
    fun `TransitBoardScreen respects ViewModel filteredDepartures while preserving original layout`() {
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

        val prevIcons = IdelisRepository.globalLineIconsMap
        val prevRoutes = IdelisRepository.globalOfficialRoutesMap
        val prevStops = IdelisRepository.globalDownloadedStopsCache
        val prevServings = IdelisRepository.globalServingsByStopName

        val scraperClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = if (chain.request().url.toString().contains("idelis.fr")) {
                    multiLineStopMonitoringHtml()
                } else {
                    "[]"
                }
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
            viewModel.selectStop(
                GtfsStop(
                    stopId = "WEB_Bosquet",
                    stopName = "Pôle Bosquet",
                    parentStation = "Bosquet"
                )
            )

            val shadowLooper = shadowOf(Looper.getMainLooper())
            val deadline = System.currentTimeMillis() + 5_000L
            while (
                System.currentTimeMillis() < deadline &&
                (viewModel.uiState.value.departures.size < 2 ||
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
            composeTestRule.onNodeWithTag("stop_header_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("board_status_strip").assertDoesNotExist()
            composeTestRule.onNodeWithTag("line_filter_row").assertDoesNotExist()
            composeTestRule.onNodeWithText("Gare de Pau", substring = true).assertExists()
            composeTestRule.onNodeWithText("Cité Multimédia", substring = true).assertExists()

            viewModel.setLineFilter("T1")
            composeTestRule.waitForIdle()
            assertEquals("T1", viewModel.uiState.value.selectedLineFilter)
            composeTestRule.onNodeWithText("Cité Multimédia", substring = true).assertExists()
            composeTestRule.onNodeWithText("Gare de Pau", substring = true).assertDoesNotExist()

            viewModel.setLineFilter(null)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Gare de Pau", substring = true).assertExists()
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

    @Test
    fun `IdelisDepartureRow shows accented on-time label for realtime and Theorique for offline schedule`() {
        val realtimeOnTime = DepartureComparison(
            id = "rt_1",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "Gare de Pau",
            routeColorHex = "FFC107",
            routeTextColorHex = "111111",
            aimedDepartureTimeFormatted = "14:20",
            expectedDepartureTimeFormatted = "14:20",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            minutesUntilDeparture = 4L,
            comparisonLabel = "À l'heure"
        )
        val theoreticalOnly = realtimeOnTime.copy(
            id = "th_1",
            isRealTime = false,
            destinationName = "Université"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                androidx.compose.foundation.layout.Column {
                    IdelisDepartureRow(departure = realtimeOnTime)
                    IdelisDepartureRow(departure = theoreticalOnly)
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("À l'heure").assertIsDisplayed()
        composeTestRule.onNodeWithText("Théorique").assertIsDisplayed()
    }

    @Test
    fun `IdelisSiriService generateSimulatedSiriVisits handles post-midnight GTFS hours cleanly`() {
        val service = IdelisSiriService()
        val visits = service.generateSimulatedSiriVisits(
            stopId = "Bosquet",
            theoreticalDepartures = listOf(
                GtfsTheoreticalDeparture(
                    stopId = "Bosquet",
                    stopName = "Pôle Bosquet",
                    routeId = "F",
                    routeShortName = "F",
                    routeLongName = "Fébus",
                    routeColor = "FFC107",
                    routeTextColor = "111111",
                    tripHeadsign = "Gare de Pau",
                    departureTime = "24:15:00"
                )
            )
        )

        assertEquals(1, visits.size)
        assertTrue(visits.first().aimedDepartureTime.contains("T00:15:00"))
    }
}
