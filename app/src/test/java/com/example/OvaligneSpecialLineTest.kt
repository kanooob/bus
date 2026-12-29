package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IdelisDatabase
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.model.TrafficAlert
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.StopServing
import com.example.data.repository.IdelisRepository
import com.example.data.repository.RouteStopsRepository
import com.example.ui.components.IdelisDepartureRow
import com.example.ui.components.IdelisDisplayFormatter
import com.example.ui.components.TrafficInfoModal
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.widget.IdelisWidgetHelper
import com.example.ui.widget.IdelisWidgetPreferences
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OvaligneSpecialLineTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val prevStops = IdelisRepository.globalDownloadedStopsCache
    private val prevServings = IdelisRepository.globalServingsByStopName
    private val prevRoutes = IdelisRepository.globalOfficialRoutesMap

    @After
    fun tearDown() {
        GtfsScheduleIndex.resetForTesting()
        IdelisRepository.globalDownloadedStopsCache = prevStops
        IdelisRepository.globalServingsByStopName = prevServings
        IdelisRepository.globalOfficialRoutesMap = prevRoutes
    }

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

    @Test
    fun `isOvaligneLineCode and buildLineCodeAliases recognize all Ovaligne variants without false positives`() {
        val validAliases = listOf(
            "OVALIGNE",
            "Ovaligne",
            "ovaligne",
            "OVALIG",
            "OVAL",
            "OVA",
            "OV",
            "Ligne OVALIGNE",
            "Navette OVALIGNE",
            "OVALIGNE A",
            "OVALIGNE_B",
            "OVALIGNE-A"
        )
        for (alias in validAliases) {
            assertTrue("Expected $alias to match Ovaligne", GtfsScheduleIndex.isOvaligneLineCode(alias))
            val expanded = GtfsScheduleIndex.buildLineCodeAliases(alias)
            assertTrue(
                "Expected aliases of $alias to contain OVALIGNE: $expanded",
                expanded.contains(GtfsScheduleIndex.OVALIGNE_LINE_CODE)
            )
            assertTrue(
                "Expected aliases of $alias to contain OVALIG: $expanded",
                expanded.contains("OVALIG")
            )
        }

        val nonMatches = listOf("", "F", "COXI", "COXITIS", "T1", "10", "OVER", "OVERTURE")
        for (other in nonMatches) {
            assertFalse("Did not expect $other to match Ovaligne", GtfsScheduleIndex.isOvaligneLineCode(other))
        }
    }

    @Test
    fun `formatLineLabel, colors, icons, and widget prefs handle Ovaligne aliases consistently`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, IdelisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = IdelisRepository(db)
        IdelisRepository.globalOfficialRoutesMap = emptyMap()

        assertEquals("Ovaligne", IdelisDisplayFormatter.formatLineLabel("OVALIGNE"))
        assertEquals("Ovaligne", IdelisDisplayFormatter.formatLineLabel("OVALIG"))
        assertEquals("Ovaligne", IdelisDisplayFormatter.formatLineLabel("Ligne OVALIGNE"))
        assertEquals("Ovaligne", IdelisDisplayFormatter.formatLineLabel("ova"))

        val (bgHex, fgHex) = repo.getRouteColors("OVALIG")
        assertEquals(GtfsScheduleIndex.OVALIGNE_COLOR_HEX, bgHex)
        assertEquals(GtfsScheduleIndex.OVALIGNE_TEXT_COLOR_HEX, fgHex)

        val iconsMap = mapOf("OVAL" to "https://data.idelis.fr/icon/ovaligne.png")
        assertEquals(
            "https://data.idelis.fr/icon/ovaligne.png",
            IdelisRepository.resolveLineIconUrl("OVALIGNE", iconsMap)
        )
        assertEquals(
            "https://data.idelis.fr/icon/ovaligne.png",
            IdelisRepository.resolveLineIconUrl("Ligne OVALIGNE", iconsMap)
        )
        assertNull(IdelisRepository.resolveLineIconUrl("OVALIGNE", emptyMap()))

        assertEquals("OVALIGNE", IdelisWidgetPreferences.normalizeLineCode("OVALIG"))
        assertEquals("OVALIGNE", IdelisWidgetPreferences.normalizeLineCode("Ligne Ovaligne"))
        assertTrue(IdelisWidgetPreferences.isValidCommercialLineCode("OVALIGNE"))
        assertTrue(IdelisWidgetPreferences.isValidCommercialLineCode("OVALIG"))
        assertEquals(
            listOf("F", "T1", "COXI", "OVALIGNE"),
            IdelisWidgetPreferences.sortLinesNaturally(listOf("OVALIG", "COXI", "T1", "F"))
        )
        db.close()
    }

    @Test
    fun `RouteStopsRepository shows Ovaligne route stops without inventing upcoming arrival times`() {
        GtfsScheduleIndex.resetForTesting()
        IdelisRepository.globalDownloadedStopsCache = emptyList()
        IdelisRepository.globalServingsByStopName = emptyMap()

        val repo = RouteStopsRepository()
        val liveDep = DepartureComparison(
            id = "live_ovaligne_1",
            lineRef = "OVALIGNE",
            lineName = "Ligne OVALIGNE",
            destinationName = "Stade du Hameau",
            routeColorHex = "005A2B",
            routeTextColorHex = "FFFFFF",
            aimedDepartureTimeFormatted = "",
            expectedDepartureTimeFormatted = "14:20",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            isDelayIndeterminate = true,
            minutesUntilDeparture = 5L,
            comparisonLabel = "Temps réel"
        )

        val fallbackDetail = repo.getRouteDetail(
            departure = liveDep,
            currentStopName = "Pôle Bosquet",
            isTerminusAtTop = false
        )
        assertEquals("Ovaligne", fallbackDetail.lineLabel)
        assertTrue("Expected Circuit B stops to be populated", fallbackDetail.stops.size >= 4)
        val currentIdx = fallbackDetail.stops.indexOfFirst { it.isCurrentStop }
        assertTrue("Expected Pôle Bosquet to be matched", currentIdx >= 0)
        assertEquals("14:20", fallbackDetail.stops[currentIdx].arrivalTimeFormatted)

        // Sans horaire réel ou théorique fourni, aucun horaire ~HH:mm ne doit être inventé pour les prochains arrêts
        val fallbackUpcoming = fallbackDetail.stops.drop(currentIdx + 1)
        assertTrue("Expected upcoming stops toward Stade du Hameau", fallbackUpcoming.isNotEmpty())
        assertTrue(
            "Expected no estimated arrival times for Ovaligne fallback stops",
            fallbackUpcoming.all { it.arrivalTimeFormatted == null && !it.isArrivalRealTime }
        )

        // Vérifier que les vraies données OpenDataSoft sous alias ("OVALIG") sont exploitées en priorité
        // sans inventer d'heures d'arrivée estimées (~HH:mm) par distance
        IdelisRepository.globalDownloadedStopsCache = listOf(
            StopServing(10, "Place de Verdun", "Verdun", "OVALIG", "Stade du Hameau", 1, "Pau", 43.3012, -0.3752),
            StopServing(11, "Pôle Bosquet", "Bosquet", "OVALIG", "Stade du Hameau", 1, "Pau", 43.2995, -0.3668),
            StopServing(12, "Arrêt Spécial Test", null, "OVALIG", "Stade du Hameau", 1, "Pau", 43.3015, -0.3640),
            StopServing(13, "Saint-Jammes", null, "OVALIG", "Stade du Hameau", 1, "Pau", 43.3060, -0.3350),
            StopServing(14, "PAU Stades du Hameau", "Hameau", "OVALIG", "Stade du Hameau", 1, "Pau", 43.3100, -0.3200)
        )
        IdelisRepository.globalServingsByStopName = IdelisRepository.globalDownloadedStopsCache
            .groupBy { IdelisRepository.getCanonicalStopName(it.stopName).lowercase() }

        val cacheDetail = repo.getRouteDetail(
            departure = liveDep,
            currentStopName = "Pôle Bosquet",
            isTerminusAtTop = false
        )
        assertTrue(cacheDetail.stops.any { it.stopName == "Arrêt Spécial Test" })
        val cacheCurrentIdx = cacheDetail.stops.indexOfFirst { it.isCurrentStop }
        val cacheUpcoming = cacheDetail.stops.drop(cacheCurrentIdx + 1)
        assertEquals(3, cacheUpcoming.size)
        assertTrue(cacheUpcoming.all { it.arrivalTimeFormatted == null && !it.isArrivalRealTime })

        // Vérifier que les horaires réels/théoriques fournis par GTFS restent affichés pour Ovaligne
        val targetCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 27)
        }
        val zipBytes = buildGtfsZipBytes(
            mapOf(
                "routes.txt" to """
                    route_id,route_short_name,route_long_name,route_color,route_text_color
                    R_OV,OV,Ovaligne,005A2B,FFFFFF
                """.trimIndent(),
                "stops.txt" to """
                    stop_id,stop_name
                    S1,Place de Verdun
                    S2,Pôle Bosquet
                    S3,PAU Stades du Hameau
                """.trimIndent(),
                "calendar.txt" to """
                    service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                    SRV_MATCH,1,1,1,1,1,1,1,20260101,20261231
                """.trimIndent(),
                "trips.txt" to """
                    route_id,service_id,trip_id,trip_headsign,direction_id
                    R_OV,SRV_MATCH,TRIP_OV1,Stade du Hameau,0
                """.trimIndent(),
                "stop_times.txt" to """
                    trip_id,arrival_time,departure_time,stop_id,stop_sequence
                    TRIP_OV1,14:15:00,14:15:00,S1,1
                    TRIP_OV1,14:20:00,14:20:00,S2,2
                    TRIP_OV1,14:32:00,14:32:00,S3,3
                """.trimIndent()
            )
        )
        assertNotNull(GtfsScheduleIndex.updateFromZipBytes(zipBytes, targetCal))
        val gtfsDetail = repo.getRouteDetail(
            departure = liveDep,
            currentStopName = "Pôle Bosquet",
            isTerminusAtTop = false
        )
        val gtfsUpcoming = gtfsDetail.stops.drop(gtfsDetail.stops.indexOfFirst { it.isCurrentStop } + 1)
        assertEquals(1, gtfsUpcoming.size)
        assertEquals("14:32", gtfsUpcoming[0].arrivalTimeFormatted)
        assertTrue(gtfsUpcoming[0].isArrivalRealTime)
        GtfsScheduleIndex.resetForTesting()
    }

    @Test
    fun `GtfsScheduleIndex resolves Ovaligne directions when matched by alias or route_long_name`() {
        val targetCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 27)
        }
        val zipBytes = buildGtfsZipBytes(
            mapOf(
                "routes.txt" to """
                    route_id,route_short_name,route_long_name,route_color,route_text_color
                    R_OV,OV,Ovaligne,005A2B,FFFFFF
                """.trimIndent(),
                "stops.txt" to """
                    stop_id,stop_name
                    S1,Place de Verdun
                    S2,Pôle Bosquet
                    S3,PAU Stades du Hameau
                """.trimIndent(),
                "calendar.txt" to """
                    service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                    SRV_MATCH,1,1,1,1,1,1,1,20260101,20261231
                """.trimIndent(),
                "trips.txt" to """
                    route_id,service_id,trip_id,trip_headsign,direction_id
                    R_OV,SRV_MATCH,TRIP_OV1,Stade du Hameau,0
                """.trimIndent(),
                "stop_times.txt" to """
                    trip_id,arrival_time,departure_time,stop_id,stop_sequence
                    TRIP_OV1,,,S1,1
                    TRIP_OV1,,,S2,2
                    TRIP_OV1,,,S3,3
                """.trimIndent()
            )
        )
        assertNotNull(GtfsScheduleIndex.updateFromZipBytes(zipBytes, targetCal))
        val dirs = GtfsScheduleIndex.getRouteDirectionsForLine("OVALIGNE")
        assertEquals(1, dirs.size)
        assertEquals(3, dirs[0].stopPatterns[0].size)
        assertEquals("005A2B", GtfsScheduleIndex.getRouteColorsForLine("OVALIGNE")?.first)
    }

    @Test
    fun `IdelisDepartureRow renders Ovaligne title and image badge without OVALIG truncation`() {
        val dep = DepartureComparison(
            id = "ovaligne_row",
            lineRef = "OVALIGNE",
            lineName = "Ligne OVALIGNE",
            destinationName = "PAU Stades du Hameau (Quai D)",
            routeColorHex = "005A2B",
            routeTextColorHex = "FFFFFF",
            aimedDepartureTimeFormatted = "",
            expectedDepartureTimeFormatted = "14:20",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            isDelayIndeterminate = true,
            minutesUntilDeparture = 4L,
            comparisonLabel = ""
        )

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                Column(modifier = Modifier.width(360.dp)) {
                    IdelisDepartureRow(departure = dep, isDarkTheme = false, onClick = {})
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Ovaligne • Quai D").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ovaligne_icon_badge", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onAllNodesWithText("OVALIG", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("OVALIG", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Ligne OVALIGNE", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Ligne OVALIGNE", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `TrafficInfoModal renders Ovaligne image badge instead of Ligne OVALIGNE text`() {
        val alerts = listOf(
            TrafficAlert(
                id = "alert_ov",
                title = "Jour de match Section Paloise",
                messageText = "La navette Ovaligne circule toutes les 15 min.",
                affectedLines = listOf("OVALIGNE"),
                severity = "INFO",
                publishedDate = ""
            )
        )
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                TrafficInfoModal(
                    alerts = alerts,
                    isDarkTheme = true,
                    onDismissRequest = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("ovaligne_icon_badge").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Ligne OVALIGNE", substring = true).assertCountEquals(0)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `widget Ovaligne badge bitmap uses brighter background in light theme than dark theme`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lightBmp = IdelisWidgetHelper.createOvaligneBadgeBitmap(context, isLightTheme = true, targetSize = 96)
        val darkBmp = IdelisWidgetHelper.createOvaligneBadgeBitmap(context, isLightTheme = false, targetSize = 96)

        assertEquals(96, lightBmp.width)
        assertEquals(96, lightBmp.height)
        val lightBgLum = ColorUtils.calculateLuminance(lightBmp.getPixel(12, 12))
        val darkBgLum = ColorUtils.calculateLuminance(darkBmp.getPixel(12, 12))
        assertTrue(
            "Expected light theme badge background ($lightBgLum) brighter than dark theme ($darkBgLum)",
            lightBgLum > darkBgLum
        )
        lightBmp.recycle()
        darkBmp.recycle()
    }
}
