package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IdelisDatabase
import com.example.data.local.OpenDataCacheManager
import com.example.data.local.PreferencesManager
import com.example.data.model.AppUpdateCheckFrequency
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.model.GtfsStop
import com.example.data.model.GtfsTheoreticalDeparture
import com.example.data.model.TrafficRefreshFrequency
import com.example.data.remote.GtfsDownloadService
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.IdelisExploreService
import com.example.data.remote.IdelisSiriService
import com.example.data.remote.IdelisWebScraperService
import com.example.data.repository.IdelisRepository
import com.example.data.repository.RouteStopsRepository
import com.example.ui.components.RouteStopsModal
import com.example.ui.screens.TransitBoardScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.TransitBoardViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.UnknownHostException
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class TheoreticalAndRouteArrivalsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun buildGtfsZipBytes(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun fastSiriFailureService(): IdelisSiriService {
        val client = OkHttpClient.Builder()
            .addInterceptor { throw UnknownHostException("offline-siri") }
            .build()
        return IdelisSiriService(okHttpClient = client)
    }

    private fun fastExploreClient(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("[]".toResponseBody(null))
                .build()
        }
        .build()

    private fun pumpLooperUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val shadowMainLooper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !predicate()) {
            shadowMainLooper.idleFor(Duration.ofMillis(60))
            Thread.sleep(20L)
        }
        shadowMainLooper.idle()
    }

    @After
    fun tearDown() {
        GtfsScheduleIndex.resetForTesting()
    }

    @Test
    fun `theoretical fallback triggers only when no live buses exist and never mixes into live buses`() = runBlocking {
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

        // Mode 0 = erreur réseau, Mode 1 = 200 OK avec 0 bus temps réel, Mode 2 = 200 OK avec 1 bus temps réel, Mode 3 = très lent (timeout)
        var mode = 0
        val webClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = chain.request().body as? FormBody
                val req = (0 until (body?.size ?: 0)).firstOrNull { body?.name(it) == "requete" }?.let { body?.value(it) }
                if (req == "stop_monitoring") {
                    when (mode) {
                        0 -> throw UnknownHostException("www.idelis.fr")
                        1 -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""<div class="alert alert-info">Aucun passage en temps réel</div>""".toResponseBody(null))
                            .build()
                        3 -> {
                            Thread.sleep(600L)
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""<div class="alert alert-info">Trop tard</div>""".toResponseBody(null))
                                .build()
                        }
                        else -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(
                                """
                                <div class="ligne-group">
                                    <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div></div>
                                    <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Hôpital F. Mitterrand - Arrêt: Pôle Bosquet</span></div></div>
                                    <div class="row"><div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">4 min</div></div></div>
                                </div>
                                """.trimIndent().toResponseBody(null)
                            )
                            .build()
                    }
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("".toResponseBody(null))
                        .build()
                }
            }
            .build()

        try {
            val repo = IdelisRepository(
                database = db,
                appContext = context,
                preferencesManager = prefs,
                siriService = fastSiriFailureService(),
                exploreService = IdelisExploreService(fastExploreClient()),
                gtfsDownloadService = GtfsDownloadService(db, fastExploreClient()),
                webScraperService = IdelisWebScraperService(client = webClient)
            ).apply {
                webMonitoringTimeoutMs = 200L
                siriFallbackTimeoutMs = 200L
            }
            val stop = GtfsStop("ID_BOSQUET", "Pôle Bosquet", "Pôle Bosquet", 43.2951, -0.3698)

            // 1. Idelis hors-service -> horaires théoriques avec drapeau prévision
            mode = 0
            val offlineResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
            assertTrue(offlineResult.isError)
            assertTrue(offlineResult.isTheoreticalFallback)
            assertTrue(offlineResult.departures.isNotEmpty())
            assertTrue(offlineResult.departures.all { !it.isRealTime && it.status == DepartureStatus.THEORETICAL_ONLY })

            // 2. Idelis HTTP 200 mais 0 bus -> AUCUN horaire théorique fantôme affiché
            mode = 1
            val emptyLiveResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
            assertFalse(emptyLiveResult.isError)
            assertFalse(emptyLiveResult.isTheoreticalFallback)
            assertTrue(emptyLiveResult.departures.isEmpty())

            // 3. Idelis très lent à répondre -> bascule sur les horaires théoriques (prévision)
            mode = 3
            val slowResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
            assertTrue(slowResult.isError)
            assertTrue(slowResult.isTheoreticalFallback)
            assertTrue(slowResult.departures.isNotEmpty())
            assertTrue(slowResult.departures.all { !it.isRealTime && it.status == DepartureStatus.THEORETICAL_ONLY })

            // 4. Idelis retourne au moins 1 bus temps réel -> AUCUN horaire théorique mélangé
            mode = 2
            val liveResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
            assertFalse(liveResult.isError)
            assertFalse(liveResult.isTheoreticalFallback)
            assertEquals(1, liveResult.departures.size)
            assertTrue(liveResult.departures.all { it.isRealTime })
        } finally {
            cacheManager.clearAll()
            IdelisRepository.globalLineIconsMap = prevIcons
            IdelisRepository.globalOfficialRoutesMap = prevRoutes
            IdelisRepository.globalDownloadedStopsCache = prevStops
            IdelisRepository.globalServingsByStopName = prevServings
        }
    }

    @Test
    fun `buildTheoreticalOnlyDepartures ignores earlier same-hour past times instead of marking them imminent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context).apply { setUsageStatsEnabled(false) }
        val db = IdelisDatabase.getInstance(context)
        val repo = IdelisRepository(
            database = db,
            appContext = context,
            preferencesManager = prefs,
            siriService = fastSiriFailureService(),
            exploreService = IdelisExploreService(fastExploreClient()),
            gtfsDownloadService = GtfsDownloadService(db, fastExploreClient()),
            webScraperService = IdelisWebScraperService(client = fastExploreClient())
        )

        val nowCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 10)
            set(Calendar.HOUR_OF_DAY, 14)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val gtfsList = listOf(
            GtfsTheoreticalDeparture(
                stopId = "S1",
                stopName = "Pôle Bosquet",
                routeId = "F",
                routeShortName = "F",
                routeLongName = "Fébus",
                routeColor = "F18700",
                routeTextColor = "121212",
                tripHeadsign = "PAU Hôpital F. Mitterrand",
                departureTime = "14:05:00" // déjà passé de 25 min
            ),
            GtfsTheoreticalDeparture(
                stopId = "S1",
                stopName = "Pôle Bosquet",
                routeId = "F",
                routeShortName = "F",
                routeLongName = "Fébus",
                routeColor = "F18700",
                routeTextColor = "121212",
                tripHeadsign = "PAU Hôpital F. Mitterrand",
                departureTime = "14:42:00" // dans 12 min
            )
        )

        val built = repo.buildTheoreticalOnlyDepartures(gtfsList = gtfsList, nowCal = nowCal)
        assertEquals(1, built.size)
        assertEquals("14:42", built.first().aimedDepartureTimeFormatted)
        assertEquals(12L, built.first().minutesUntilDeparture)
        assertFalse(built.first().isRealTime)
        assertEquals(DepartureStatus.THEORETICAL_ONLY, built.first().status)
    }

    @Test
    fun `TransitBoardScreen renders theoretical forecast banner only when fallback active and hides it with live bus`() {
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

        val returnLiveBus = AtomicBoolean(false)
        val mockWebClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = chain.request().body as? FormBody
                val req = (0 until (body?.size ?: 0)).firstOrNull { body?.name(it) == "requete" }?.let { body?.value(it) }
                if (req == "stop_monitoring") {
                    if (!returnLiveBus.get()) {
                        throw UnknownHostException("idelis-down")
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """
                            <div class="ligne-group">
                                <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div></div>
                                <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Hôpital F. Mitterrand - Arrêt: Pôle Bosquet</span></div></div>
                                <div class="row"><div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">6 min</div></div></div>
                            </div>
                            """.trimIndent().toResponseBody(null)
                        )
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("".toResponseBody(null))
                        .build()
                }
            }
            .build()

        var viewModel: TransitBoardViewModel? = null
        try {
            val repo = IdelisRepository(
                database = db,
                appContext = context,
                preferencesManager = prefs,
                siriService = fastSiriFailureService(),
                exploreService = IdelisExploreService(fastExploreClient()),
                gtfsDownloadService = GtfsDownloadService(db, fastExploreClient()),
                webScraperService = IdelisWebScraperService(client = mockWebClient)
            )
            viewModel = TransitBoardViewModel(repo, prefs)

            composeTestRule.setContent {
                MyApplicationTheme(darkTheme = false) {
                    TransitBoardScreen(
                        viewModel = viewModel!!,
                        effectiveDarkTheme = false
                    )
                }
            }

            pumpLooperUntil {
                !viewModel!!.uiState.value.isLoading && viewModel!!.uiState.value.departures.isNotEmpty()
            }
            composeTestRule.waitForIdle()

            // En mode repli théorique : la bannière prévisions théoriques est affichée
            assertTrue(viewModel!!.uiState.value.isTheoreticalFallback)
            composeTestRule.onNodeWithTag("theoretical_forecast_banner").assertIsDisplayed()
            composeTestRule.onNodeWithText("Prévisions — Horaires théoriques", ignoreCase = true).assertIsDisplayed()

            // Lorsque le temps réel revient : la bannière prévisions disparaît
            returnLiveBus.set(true)
            viewModel!!.refreshDepartures(isManual = true, forceRefresh = true)
            pumpLooperUntil {
                !viewModel!!.uiState.value.isManualRefreshing && !viewModel!!.uiState.value.isTheoreticalFallback
            }
            composeTestRule.waitForIdle()

            assertFalse(viewModel!!.uiState.value.isTheoreticalFallback)
            assertEquals(0, composeTestRule.onAllNodesWithTag("theoretical_forecast_banner").fetchSemanticsNodes().size)
        } finally {
            viewModel?.onClearedForTesting()
            cacheManager.clearAll()
        }
    }

    @Test
    fun `RouteStopsRepository matches the exact bus trip and propagates delay to next-stop arrival times`() {
        val targetCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 10) // Mardi
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 10)
            set(Calendar.SECOND, 0)
        }

        val zipBytes = buildGtfsZipBytes(
            mapOf(
                "routes.txt" to """
                    route_id,route_short_name,route_long_name,route_color,route_text_color
                    R_F,F,Fébus,F18700,121212
                """.trimIndent(),
                "stops.txt" to """
                    stop_id,stop_name
                    S1,PAU Gare de Pau
                    S2,Barthou - Beaumont
                    S3,Pôle Bosquet
                    S4,Les Halles - Despourrins
                    S5,PAU Hôpital F. Mitterrand
                """.trimIndent(),
                "calendar.txt" to """
                    service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                    SRV_SEM,1,1,1,1,1,0,0,20260101,20261231
                """.trimIndent(),
                "trips.txt" to """
                    route_id,service_id,trip_id,trip_headsign,direction_id
                    R_F,SRV_SEM,TRIP_1015,PAU Hôpital F. Mitterrand,0
                    R_F,SRV_SEM,TRIP_1100,PAU Hôpital F. Mitterrand,0
                """.trimIndent(),
                "stop_times.txt" to """
                    trip_id,arrival_time,departure_time,stop_id,stop_sequence
                    TRIP_1015,10:08:00,10:08:00,S1,1
                    TRIP_1015,10:11:00,10:11:00,S2,2
                    TRIP_1015,10:15:00,10:15:00,S3,3
                    TRIP_1015,10:20:00,10:20:00,S4,4
                    TRIP_1015,10:27:00,10:27:00,S5,5
                    TRIP_1100,10:52:00,10:52:00,S1,1
                    TRIP_1100,10:55:00,10:55:00,S2,2
                    TRIP_1100,11:00:00,11:00:00,S3,3
                    TRIP_1100,11:06:00,11:06:00,S4,4
                    TRIP_1100,11:14:00,11:14:00,S5,5
                """.trimIndent()
            )
        )

        val snapshot = GtfsScheduleIndex.updateFromZipBytes(zipBytes, targetCal)
        assertNotNull(snapshot)

        val repo = RouteStopsRepository()

        // 1. Bus de 10:15 en temps réel avec +3 min de retard -> le bon bus (TRIP_1015) doit être choisi et décalé de +3 min
        val delayed1015 = DepartureComparison(
            id = "live_f_1015",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "PAU Hôpital F. Mitterrand",
            routeColorHex = "F18700",
            routeTextColorHex = "121212",
            aimedDepartureTimeFormatted = "10:15",
            expectedDepartureTimeFormatted = "10:18",
            delayMinutes = 3,
            status = DepartureStatus.DELAYED,
            isRealTime = true,
            minutesUntilDeparture = 8L,
            comparisonLabel = "10:15 -> 10:18"
        )

        val detailDelayed = repo.getRouteDetail(
            departure = delayed1015,
            currentStopName = "Pôle Bosquet",
            isTerminusAtTop = false
        )
        assertEquals(5, detailDelayed.totalStopsCount)
        val bySeqDelayed = detailDelayed.stops.associateBy { it.sequenceIndex }

        // Arrêts déjà passés avant l'arrêt actuel : pas d'heure d'arrivée
        assertTrue(bySeqDelayed[1]!!.isPassedBeforeCurrent)
        assertNull(bySeqDelayed[1]!!.arrivalTimeFormatted)
        assertTrue(bySeqDelayed[2]!!.isPassedBeforeCurrent)
        assertNull(bySeqDelayed[2]!!.arrivalTimeFormatted)

        // Arrêt actuel et prochains arrêts : heures du TRIP_1015 décalées de +3 min
        assertTrue(bySeqDelayed[3]!!.isCurrentStop)
        assertEquals("10:18", bySeqDelayed[3]!!.arrivalTimeFormatted)
        assertTrue(bySeqDelayed[3]!!.isArrivalRealTime)

        assertEquals("10:23", bySeqDelayed[4]!!.arrivalTimeFormatted)
        assertTrue(bySeqDelayed[4]!!.isArrivalRealTime)

        assertEquals("10:30", bySeqDelayed[5]!!.arrivalTimeFormatted)
        assertTrue(bySeqDelayed[5]!!.isArrivalRealTime)

        // 2. Bus de 11:00 en prévision théorique -> doit cibler TRIP_1100 sans décalage temps réel
        val theo1100 = DepartureComparison(
            id = "theo_f_1100",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "PAU Hôpital F. Mitterrand",
            routeColorHex = "F18700",
            routeTextColorHex = "121212",
            aimedDepartureTimeFormatted = "11:00",
            expectedDepartureTimeFormatted = "11:00",
            delayMinutes = 0,
            status = DepartureStatus.THEORETICAL_ONLY,
            isRealTime = false,
            minutesUntilDeparture = 50L,
            comparisonLabel = "Prévision théorique • 11:00"
        )

        val detailTheo = repo.getRouteDetail(
            departure = theo1100,
            currentStopName = "Pôle Bosquet",
            isTerminusAtTop = false
        )
        val bySeqTheo = detailTheo.stops.associateBy { it.sequenceIndex }
        assertEquals("11:00", bySeqTheo[3]!!.arrivalTimeFormatted)
        assertEquals("11:06", bySeqTheo[4]!!.arrivalTimeFormatted)
        assertEquals("11:14", bySeqTheo[5]!!.arrivalTimeFormatted)
        assertFalse(bySeqTheo[4]!!.isArrivalRealTime)

        // 3. Vérification visuelle dans RouteStopsModal : affichage des horaires des prochains arrêts
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                RouteStopsModal(
                    routeDetail = detailDelayed,
                    currentStopName = "Pôle Bosquet",
                    isDarkTheme = false,
                    onStopSelected = {},
                    onDismissRequest = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("stop_arrival_time_3", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNode(
            hasText("10:18") and hasParent(hasTestTag("stop_arrival_time_3")),
            useUnmergedTree = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("stop_arrival_time_4", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("10:23", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("stop_arrival_time_5", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("10:30", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithTag("stop_arrival_time_1", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("stop_arrival_time_2", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `RouteStopsModal shows interpolated GTFS and OpenData fallback arrival times when non-timepoints or missing GTFS`() {
        val targetCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 10)
            set(Calendar.HOUR_OF_DAY, 14)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }

        val zipBytes = buildGtfsZipBytes(
            mapOf(
                "routes.txt" to """
                    route_id,route_short_name,route_long_name,route_color,route_text_color
                    R_T1,T1,Temporis T1,E30613,FFFFFF
                """.trimIndent(),
                "stops.txt" to """
                    stop_id,stop_name
                    S1,Place de Verdun
                    S2,Pôle Bosquet
                    S3,Les Halles - Despourrins
                    S4,PAU Cité Multimédia
                """.trimIndent(),
                "calendar.txt" to """
                    service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                    SRV_SEM,1,1,1,1,1,0,0,20260101,20261231
                """.trimIndent(),
                "trips.txt" to """
                    route_id,service_id,trip_id,trip_headsign,direction_id
                    R_T1,SRV_SEM,TRIP_1410,PAU Cité Multimédia,0
                """.trimIndent(),
                "stop_times.txt" to """
                    trip_id,arrival_time,departure_time,stop_id,stop_sequence
                    TRIP_1410,14:04:00,14:04:00,S1,1
                    TRIP_1410,,,S2,2
                    TRIP_1410,,,S3,3
                    TRIP_1410,14:16:00,14:16:00,S4,4
                """.trimIndent()
            )
        )
        assertNotNull(GtfsScheduleIndex.updateFromZipBytes(zipBytes, targetCal))

        val repo = RouteStopsRepository()
        val depT1 = DepartureComparison(
            id = "live_t1_1408",
            lineRef = "T1",
            lineName = "Temporis T1",
            destinationName = "PAU Cité Multimédia",
            routeColorHex = "E30613",
            routeTextColorHex = "FFFFFF",
            aimedDepartureTimeFormatted = "14:08",
            expectedDepartureTimeFormatted = "14:10",
            delayMinutes = 2,
            status = DepartureStatus.DELAYED,
            isRealTime = true,
            minutesUntilDeparture = 10L,
            comparisonLabel = "14:08 -> 14:10"
        )

        val detail = repo.getRouteDetail(depT1, currentStopName = "Pôle Bosquet", isTerminusAtTop = false)
        val bySeq = detail.stops.associateBy { it.sequenceIndex }
        assertNull(bySeq[1]!!.arrivalTimeFormatted)
        assertEquals("14:10", bySeq[2]!!.arrivalTimeFormatted)
        assertEquals("14:14", bySeq[3]!!.arrivalTimeFormatted)
        assertEquals("14:18", bySeq[4]!!.arrivalTimeFormatted)

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                RouteStopsModal(
                    routeDetail = detail,
                    currentStopName = "Pôle Bosquet",
                    isDarkTheme = false,
                    onStopSelected = {},
                    onDismissRequest = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("stop_arrival_time_2", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("stop_arrival_time_3", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("stop_arrival_time_4", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `OpenDataCacheManager binary GTFS snapshot and stops cache hydrate without ZIP decompression`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheManager = OpenDataCacheManager(context)
        cacheManager.clearAll()

        val prevStops = IdelisRepository.globalDownloadedStopsCache
        val prevServings = IdelisRepository.globalServingsByStopName

        try {
            val todayCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ)
            val todayStr = GtfsScheduleIndex.currentDateString(todayCal)
            val zipBytes = buildGtfsZipBytes(
                mapOf(
                    "routes.txt" to """
                        route_id,route_short_name,route_long_name,route_color,route_text_color
                        R_F,F,Fébus,F18700,121212
                    """.trimIndent(),
                    "stops.txt" to """
                        stop_id,stop_name
                        S1,PAU Gare de Pau
                        S2,Pôle Bosquet
                        S3,PAU Hôpital F. Mitterrand
                    """.trimIndent(),
                    "calendar.txt" to """
                        service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                        SRV_ALL,1,1,1,1,1,1,1,20200101,20301231
                    """.trimIndent(),
                    "trips.txt" to """
                        route_id,service_id,trip_id,trip_headsign,direction_id
                        R_F,SRV_ALL,TRIP_FAST,PAU Hôpital F. Mitterrand,0
                    """.trimIndent(),
                    "stop_times.txt" to """
                        trip_id,arrival_time,departure_time,stop_id,stop_sequence
                        TRIP_FAST,12:00:00,12:00:00,S1,1
                        TRIP_FAST,12:06:00,12:06:00,S2,2
                        TRIP_FAST,12:18:00,12:18:00,S3,3
                    """.trimIndent()
                )
            )

            val builtSnapshot = GtfsScheduleIndex.updateFromZipBytes(zipBytes, todayCal)
            assertNotNull(builtSnapshot)
            assertEquals(todayStr, builtSnapshot!!.dateStr)

            // Sauvegarder uniquement le snapshot binaire rapide (sans sauvegarder le ZIP) et le cache arrêts
            cacheManager.saveGtfsSnapshot(builtSnapshot, savedAtMs = 123456789L)
            cacheManager.saveStopsByLine(
                listOf(
                    com.example.data.remote.StopServing(
                        timeo = 1,
                        stopName = "Pôle Bosquet",
                        pole = "Bosquet",
                        lineRef = "F",
                        direction = "PAU Hôpital F. Mitterrand",
                        sens = 1,
                        commune = "Pau",
                        lat = 43.2995,
                        lon = -0.3668
                    )
                ),
                savedAtMs = 123456789L
            )

            // Une date différente doit rejeter le snapshot binaire
            assertNull(cacheManager.loadGtfsSnapshot(expectedDateStr = "19990101"))

            // Réinitialiser la RAM puis hydrater via le repository
            GtfsScheduleIndex.resetForTesting()
            IdelisRepository.globalDownloadedStopsCache = emptyList()
            IdelisRepository.globalServingsByStopName = emptyMap()

            val db = IdelisDatabase.getInstance(context)
            val prefs = PreferencesManager(context).apply { setUsageStatsEnabled(false) }
            val repo = IdelisRepository(
                database = db,
                appContext = context,
                preferencesManager = prefs,
                siriService = fastSiriFailureService(),
                exploreService = IdelisExploreService(fastExploreClient()),
                gtfsDownloadService = GtfsDownloadService(db, fastExploreClient()),
                webScraperService = IdelisWebScraperService(client = fastExploreClient())
            )
            repo.hydrateScheduleAndStopsFromDiskIfNeeded()

            assertNotNull(GtfsScheduleIndex.current)
            assertEquals(todayStr, GtfsScheduleIndex.current?.dateStr)
            assertEquals(1, IdelisRepository.globalDownloadedStopsCache.size)

            val deps = GtfsScheduleIndex.getDeparturesForStop("Pôle Bosquet", "Bosquet", todayCal)
            assertEquals(1, deps.size)
            assertEquals("12:06:00", deps.first().departureTime)

            val routeDirs = GtfsScheduleIndex.getRouteDirectionsForLine("F")
            assertEquals(1, routeDirs.size)
            assertEquals(3, routeDirs.first().stopPatterns.first().size)
        } finally {
            cacheManager.clearAll()
            GtfsScheduleIndex.resetForTesting()
            IdelisRepository.globalDownloadedStopsCache = prevStops
            IdelisRepository.globalServingsByStopName = prevServings
        }
    }

    @Test
    fun `OpenDataCacheManager extracts only useful GTFS files once and hydrates without ZIP`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheManager = OpenDataCacheManager(context)
        val prevStops = IdelisRepository.globalDownloadedStopsCache
        val prevServings = IdelisRepository.globalServingsByStopName
        try {
            cacheManager.clearAll()
            GtfsScheduleIndex.resetForTesting()

            val zipBytes = buildGtfsZipBytes(
                mapOf(
                    "agency.txt" to "agency_id,agency_name,agency_url,agency_timezone\nIDELIS,Idelis,https://www.idelis.fr,Europe/Paris\n",
                    "shapes.txt" to "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\nSH1,43.2995,-0.3668,1\n",
                    "routes.txt" to """
                        route_id,route_short_name,route_long_name,route_color,route_text_color
                        R_T1,T1,Temporis 1,E50914,FFFFFF
                    """.trimIndent(),
                    "stops.txt" to """
                        stop_id,stop_name
                        S1,PAU Gare de Pau
                        S2,Pôle Bosquet
                    """.trimIndent(),
                    "calendar.txt" to """
                        service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                        SRV_ALL,1,1,1,1,1,1,1,20200101,20301231
                    """.trimIndent(),
                    "calendar_dates.txt" to "service_id,date,exception_type\n",
                    "trips.txt" to """
                        route_id,service_id,trip_id,trip_headsign,direction_id
                        R_T1,SRV_ALL,TRIP_T1,Pôle Bosquet,0
                    """.trimIndent(),
                    "stop_times.txt" to """
                        trip_id,arrival_time,departure_time,stop_id,stop_sequence
                        TRIP_T1,14:10:00,14:10:00,S1,1
                        TRIP_T1,14:18:00,14:18:00,S2,2
                    """.trimIndent()
                )
            )

            assertTrue(cacheManager.saveGtfsFromZipBytes(zipBytes, savedAtMs = 987654321L))
            // L'archive ZIP brute ne doit pas rester sur disque
            assertNull(cacheManager.loadGtfsZipBytes())

            // Seuls les 6 fichiers GTFS utiles doivent exister dans le dossier extrait
            val extractedEntry = cacheManager.getGtfsExtractedDir()
            assertNotNull(extractedEntry)
            val dir = extractedEntry!!.value
            val extractedNames = dir.listFiles()?.map { it.name }?.toSet().orEmpty()
            assertTrue(extractedNames.containsAll(setOf("routes.txt", "stops.txt", "trips.txt", "stop_times.txt", "calendar.txt")))
            assertFalse("shapes.txt ne doit pas être conservé", extractedNames.contains("shapes.txt"))
            assertFalse("agency.txt ne doit pas être conservé", extractedNames.contains("agency.txt"))

            // Sans snapshot binaire du jour, l'hydratation lit directement les fichiers extraits
            val db = IdelisDatabase.getInstance(context)
            val prefs = PreferencesManager(context).apply { setUsageStatsEnabled(false) }
            val repo = IdelisRepository(
                database = db,
                appContext = context,
                preferencesManager = prefs,
                siriService = fastSiriFailureService(),
                exploreService = IdelisExploreService(fastExploreClient()),
                gtfsDownloadService = GtfsDownloadService(db, fastExploreClient()),
                webScraperService = IdelisWebScraperService(client = fastExploreClient())
            )
            repo.hydrateScheduleAndStopsFromDiskIfNeeded()

            assertNotNull(GtfsScheduleIndex.current)
            val deps = GtfsScheduleIndex.getDeparturesForStop("Pôle Bosquet", "Bosquet")
            assertEquals(1, deps.size)
            assertEquals("14:18:00", deps.first().departureTime)
            // Et le snapshot binaire du jour a été généré automatiquement pour les lancements suivants
            assertNotNull(cacheManager.loadGtfsSnapshot())
        } finally {
            cacheManager.clearAll()
            GtfsScheduleIndex.resetForTesting()
            IdelisRepository.globalDownloadedStopsCache = prevStops
            IdelisRepository.globalServingsByStopName = prevServings
        }
    }
}
