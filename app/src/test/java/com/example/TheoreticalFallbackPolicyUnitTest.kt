package com.example

import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.example.data.local.CalendarDao
import com.example.data.local.IdelisDatabase
import com.example.data.local.RouteDao
import com.example.data.local.StopDao
import com.example.data.local.StopTimeDao
import com.example.data.model.DepartureStatus
import com.example.data.model.GtfsCalendar
import com.example.data.model.GtfsCalendarDate
import com.example.data.model.GtfsRoute
import com.example.data.model.GtfsStop
import com.example.data.model.GtfsStopTime
import com.example.data.model.GtfsTheoreticalDeparture
import com.example.data.model.GtfsTrip
import com.example.data.remote.GtfsDownloadService
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.IdelisExploreService
import com.example.data.remote.IdelisSiriService
import com.example.data.remote.IdelisWebScraperService
import com.example.data.remote.OfficialRouteGtfs
import com.example.data.remote.StopServing
import com.example.data.repository.IdelisRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

class TheoreticalFallbackPolicyUnitTest {

    private var prevIcons: Map<String, String> = emptyMap()
    private var prevRoutes: Map<String, OfficialRouteGtfs> = emptyMap()
    private var prevStops: List<StopServing> = emptyList()
    private var prevServings: Map<String, List<StopServing>> = emptyMap()

    @Before
    fun setUp() {
        prevIcons = IdelisRepository.globalLineIconsMap
        prevRoutes = IdelisRepository.globalOfficialRoutesMap
        prevStops = IdelisRepository.globalDownloadedStopsCache
        prevServings = IdelisRepository.globalServingsByStopName

        IdelisRepository.globalLineIconsMap = mapOf("F" to "https://www.idelis.fr/fileadmin/user_upload/pictos/F.png")
        IdelisRepository.globalOfficialRoutesMap = mapOf(
            "F" to OfficialRouteGtfs(
                lineCode = "F",
                descriptif = "Fébus",
                descriptifParSens = "PAU Gare de Pau - PAU Hôpital F. Mitterrand",
                terminus1 = "PAU Hôpital F. Mitterrand",
                terminus2 = "PAU Gare de Pau",
                colorHex = "F18700",
                sens = 1
            )
        )
        IdelisRepository.globalDownloadedStopsCache = listOf(
            StopServing(1, "Pôle Bosquet", "Bosquet", "F", "PAU Hôpital F. Mitterrand", 1, "Pau", 43.2995, -0.3668)
        )
        IdelisRepository.globalServingsByStopName = IdelisRepository.globalDownloadedStopsCache
            .groupBy { IdelisRepository.getCanonicalStopName(it.stopName).lowercase() }
    }

    @After
    fun tearDown() {
        GtfsScheduleIndex.resetForTesting()
        IdelisRepository.globalLineIconsMap = prevIcons
        IdelisRepository.globalOfficialRoutesMap = prevRoutes
        IdelisRepository.globalDownloadedStopsCache = prevStops
        IdelisRepository.globalServingsByStopName = prevServings
    }

    private fun fastFailureClient(message: String): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { throw UnknownHostException(message) }
        .build()

    private class FakeIdelisDatabase : IdelisDatabase() {
        private val stops = mutableListOf(
            GtfsStop("ID_BOSQUET", "Pôle Bosquet", "Pôle Bosquet", 43.2951, -0.3698, parentStation = "Bosquet")
        )

        override fun stopDao(): StopDao = object : StopDao {
            override fun getAllStops(): Flow<List<GtfsStop>> = flowOf(stops.toList())
            override suspend fun getStopById(stopId: String): GtfsStop? = stops.firstOrNull { it.stopId == stopId }
            override fun searchStops(query: String): Flow<List<GtfsStop>> = flowOf(stops.filter { it.stopName.contains(query, true) })
            override suspend fun insertStops(stops: List<GtfsStop>) {
                for (s in stops) {
                    this@FakeIdelisDatabase.stops.removeAll { it.stopId == s.stopId }
                    this@FakeIdelisDatabase.stops.add(s)
                }
            }
            override suspend fun getStopCount(): Int = stops.size
            override suspend fun getAllStopsList(): List<GtfsStop> = stops.toList()
            override suspend fun deleteStopById(stopId: String) {
                stops.removeAll { it.stopId == stopId }
            }
            override suspend fun clearAllStops() {
                stops.clear()
            }
        }

        override fun routeDao(): RouteDao = object : RouteDao {
            override fun getAllRoutes(): Flow<List<GtfsRoute>> = flowOf(emptyList())
            override suspend fun getRouteById(routeId: String): GtfsRoute? = null
            override suspend fun insertRoutes(routes: List<GtfsRoute>) {}
            override suspend fun getRouteCount(): Int = 0
            override suspend fun clearAllRoutes() {}
        }

        override fun stopTimeDao(): StopTimeDao = object : StopTimeDao {
            override suspend fun getUpcomingDepartures(stopId: String, fromTime: String, limit: Int): List<GtfsTheoreticalDeparture> = emptyList()
            override suspend fun getAllDeparturesForStop(stopId: String, limit: Int): List<GtfsTheoreticalDeparture> = emptyList()
            override suspend fun insertTrips(trips: List<GtfsTrip>) {}
            override suspend fun insertStopTimes(stopTimes: List<GtfsStopTime>) {}
            override suspend fun getTripCount(): Int = 0
            override suspend fun getStopTimeCount(): Int = 0
            override suspend fun clearAllTrips() {}
            override suspend fun clearAllStopTimes() {}
        }

        override fun calendarDao(): CalendarDao = object : CalendarDao {
            override fun getAllCalendars(): Flow<List<GtfsCalendar>> = flowOf(emptyList())
            override suspend fun insertCalendars(calendars: List<GtfsCalendar>) {}
            override suspend fun getCalendarCount(): Int = 0
            override suspend fun clearAllCalendars() {}
            override suspend fun getExceptionsForDate(date: String): List<GtfsCalendarDate> = emptyList()
            override suspend fun insertCalendarDates(dates: List<GtfsCalendarDate>) {}
            override suspend fun getCalendarDatesCount(): Int = 0
            override suspend fun clearAllCalendarDates() {}
        }

        override fun createInvalidationTracker(): InvalidationTracker {
            return InvalidationTracker(this, emptyMap(), emptyMap(), "stops")
        }

        override fun clearAllTables() {}

        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper {
            return object : SupportSQLiteOpenHelper {
                override val databaseName: String? = null
                override fun setWriteAheadLoggingEnabled(enabled: Boolean) {}
                override val writableDatabase: SupportSQLiteDatabase
                    get() = throw UnsupportedOperationException()
                override val readableDatabase: SupportSQLiteDatabase
                    get() = throw UnsupportedOperationException()
                override fun close() {}
            }
        }
    }

    @Test
    fun `theoretical fallback activates ONLY on site failure or slow timeout, never when site confirms no buses`() = runBlocking {
        // 0 = 200 OK aucun passage, 1 = 200 OK avec seulement horaires théoriques non temps réel,
        // 2 = erreur HTTP 503, 3 = réponse très lente (timeout), 4 = 200 OK avec bus temps réel
        val mode = AtomicInteger(0)
        val siriCalls = AtomicInteger(0)

        val webClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = chain.request().body as? FormBody
                val req = (0 until (body?.size ?: 0))
                    .firstOrNull { body?.name(it) == "requete" }
                    ?.let { body?.value(it) }

                if (req == "stop_monitoring") {
                    when (mode.get()) {
                        0 -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""<div class="alert alert-info">Aucun passage prévu actuellement</div>""".toResponseBody(null))
                            .build()
                        1 -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(
                                """
                                <div class="ligne-group">
                                    <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div></div>
                                    <div class="row"><div class="col-12"><span class="text-black-50">Direction: PAU Hôpital F. Mitterrand - Arrêt: Pôle Bosquet</span></div></div>
                                    <div class="row"><div class="col-3 pr-1"><div class="p-1 text-center border rounded">23:55</div></div></div>
                                </div>
                                """.trimIndent().toResponseBody(null)
                            )
                            .build()
                        2 -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(503)
                            .message("Service Unavailable")
                            .body("Service Unavailable".toResponseBody(null))
                            .build()
                        3 -> {
                            Thread.sleep(700L)
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""<div class="alert alert-info">Trop lent</div>""".toResponseBody(null))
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

        val siriClient = OkHttpClient.Builder()
            .addInterceptor {
                siriCalls.incrementAndGet()
                throw UnknownHostException("api.idelis.fr")
            }
            .build()

        val fakeDb = FakeIdelisDatabase()
        val failClient = fastFailureClient("offline")
        val repo = IdelisRepository(
            database = fakeDb,
            appContext = null,
            preferencesManager = null,
            siriService = IdelisSiriService(okHttpClient = siriClient),
            exploreService = IdelisExploreService(failClient),
            gtfsDownloadService = GtfsDownloadService(fakeDb, failClient),
            webScraperService = IdelisWebScraperService(client = webClient)
        ).apply {
            webMonitoringTimeoutMs = 200L
            siriFallbackTimeoutMs = 150L
            reResolveTimeoutMs = 200L
        }

        val stop = GtfsStop("ID_BOSQUET", "Pôle Bosquet", "Pôle Bosquet", 43.2951, -0.3698, parentStation = "Bosquet")

        // 1. Site répond HTTP 200 sans aucun passage -> aucun bus théorique affiché
        mode.set(0)
        val noBusResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
        assertFalse(noBusResult.isError)
        assertFalse(noBusResult.isTheoreticalFallback)
        assertTrue(noBusResult.departures.isEmpty())
        assertEquals(0, siriCalls.get())

        // 2. Site répond HTTP 200 sans bus temps réel -> aucun horaire théorique affiché
        mode.set(1)
        val nonRealtimeOnlyResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
        assertFalse(nonRealtimeOnlyResult.isError)
        assertFalse(nonRealtimeOnlyResult.isTheoreticalFallback)
        assertTrue(nonRealtimeOnlyResult.departures.isEmpty())
        assertEquals(0, siriCalls.get())

        // 3. Site en panne (HTTP 503) -> repli théorique actif
        mode.set(2)
        val errorResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
        assertTrue(errorResult.isError)
        assertTrue(errorResult.isTheoreticalFallback)
        assertTrue(errorResult.departures.isNotEmpty())
        assertTrue(errorResult.departures.all { !it.isRealTime && it.status == DepartureStatus.THEORETICAL_ONLY })

        // 4. Site très lent à répondre (> webMonitoringTimeoutMs) -> bascule rapide vers les horaires théoriques
        mode.set(3)
        val t0 = System.currentTimeMillis()
        val slowResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("La bascule doit être rapide après dépassement du délai ($elapsed ms)", elapsed < 600L)
        assertTrue(slowResult.isError)
        assertTrue(slowResult.isTheoreticalFallback)
        assertTrue(slowResult.departures.isNotEmpty())
        assertTrue(slowResult.statusMessage.contains("trop lent", ignoreCase = true))

        // 5. Site répond normalement avec un bus temps réel -> temps réel affiché sans prévisions théoriques
        mode.set(4)
        val liveResult = repo.getDeparturesForStop(stop.stopId, forceRefresh = true, stopOverride = stop)
        assertFalse(liveResult.isError)
        assertFalse(liveResult.isTheoreticalFallback)
        assertEquals(1, liveResult.departures.size)
        assertTrue(liveResult.departures.first().isRealTime)
    }
}
