package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IdelisDatabase
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.model.GtfsStop
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.StopServing
import com.example.data.repository.IdelisRepository
import com.example.data.repository.RouteStopsRepository
import com.example.data.repository.StopSearchMatcher
import com.example.ui.viewmodel.TransitBoardViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StopNameMatchingGeneralTest {

    private val prevStops = IdelisRepository.globalDownloadedStopsCache
    private val prevServings = IdelisRepository.globalServingsByStopName

    @After
    fun tearDown() {
        GtfsScheduleIndex.resetForTesting()
        IdelisRepository.globalDownloadedStopsCache = prevStops
        IdelisRepository.globalServingsByStopName = prevServings
    }

    @Test
    fun `selectBestMatchingItem matches omitted generic prefixes and French abbreviations`() {
        val stops = listOf(
            "Lycée Saint John Perse",
            "Lycée Saint Cricq",
            "Saint-Jammes",
            "PAU Avenue Jean Mermoz",
            "Place de Verdun",
            "Boulevard Alsace Lorraine",
            "Faculté",
            "PAU Stades du Hameau",
            "Mairie de Billère",
            "Mairie de Lons",
            "Collège Barthou",
            "Les Halles - Despourrins",
            "Gare de Croix du Prince"
        )

        fun best(query: String): String? = StopSearchMatcher.selectBestMatchingItem(
            targetStopName = query,
            items = stops,
            nameSelector = { it }
        )

        assertEquals("Lycée Saint John Perse", best("Saint-John Perse"))
        assertEquals("Lycée Saint John Perse", best("St-John Perse"))
        assertEquals("Saint-Jammes", best("St Jammes"))
        assertEquals("PAU Avenue Jean Mermoz", best("Av. Jean Mermoz"))
        assertEquals("Place de Verdun", best("Pl. de Verdun"))
        assertEquals("Place de Verdun", best("Verdun"))
        assertEquals("Boulevard Alsace Lorraine", best("Bd Alsace Lorraine"))
        assertEquals("Faculté", best("Facultés"))
        assertEquals("PAU Stades du Hameau", best("Stade du Hameau"))

        // Cas négatifs : aucun faux positif sur des arrêts différents
        assertNull(best("Mairie de Billère".replace("Billère", "Pau")))
        assertNull(best("Les Halles Médiathèque"))
        assertNull(best("Gare de Pau"))
        assertNull(best("Lycée Barthou"))
        assertNull(best("Mairie"))
    }

    @Test
    fun `scoreStopNamePair keeps exact matches ranked above generic-prefix matches and rejects unrelated stops`() {
        val exact = StopSearchMatcher.scoreStopNamePair("Place de Verdun", "Place de Verdun")
        val noCity = StopSearchMatcher.scoreStopNamePair("Place de Verdun", "PAU Place de Verdun")
        val withGeneric = StopSearchMatcher.scoreStopNamePair("Saint-John Perse", "Lycée Saint John Perse")
        val wrongLycee = StopSearchMatcher.scoreStopNamePair("Saint-John Perse", "Lycée Saint Cricq")
        val wrongMairie = StopSearchMatcher.scoreStopNamePair("Mairie de Lons", "Mairie de Billère")

        assertTrue("Expected exact > noCity", exact > noCity)
        assertTrue("Expected withGeneric >= threshold ($withGeneric)", withGeneric >= StopSearchMatcher.DEFAULT_MIN_STOP_MATCH_SCORE)
        assertTrue("Expected wrongLycee < threshold ($wrongLycee)", wrongLycee < StopSearchMatcher.DEFAULT_MIN_STOP_MATCH_SCORE)
        assertTrue("Expected wrongMairie < threshold ($wrongMairie)", wrongMairie < StopSearchMatcher.DEFAULT_MIN_STOP_MATCH_SCORE)
    }

    @Test
    fun `resolveStopFromRouteDetail matches shortened stop name in allStops and OpenData cache`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, IdelisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = IdelisRepository(db)
            val vm = TransitBoardViewModel(repo)

            val allStops = listOf(
                GtfsStop(stopId = "1", stopName = "Lycée Saint Cricq", stopLat = 43.30, stopLon = -0.37, parentStation = "STCRICQ"),
                GtfsStop(stopId = "2", stopName = "Lycée Saint John Perse", stopLat = 43.3142, stopLon = -0.3651, parentStation = "STJOHNPERSE"),
                GtfsStop(stopId = "3", stopName = "PAU Stades du Hameau", stopLat = 43.3100, stopLon = -0.3200, parentStation = "HAMEAU")
            )
            val matchedFromAllStops = vm.resolveStopForRouteSelection(
                stopName = "Saint-John Perse",
                allStops = allStops,
                downloadedStopsCache = emptyList(),
                servingsByStopName = emptyMap()
            )
            assertEquals("Lycée Saint John Perse", matchedFromAllStops.stopName)
            assertEquals("STJOHNPERSE", matchedFromAllStops.parentStation)

            // Repli cache OpenDataSoft si absent de allStops (préfère l'entrée avec pôle et coordonnées GPS)
            val servings = listOf(
                StopServing(10, "Lycée Saint John Perse", null, "OVALIGNE", "Stade du Hameau", 1, "Pau", 0.0, 0.0),
                StopServing(11, "Lycée Saint John Perse", "STJOHNPERSE", "F", "Hôpital", 1, "Pau", 43.3142, -0.3651)
            )
            val matchedFromCache = vm.resolveStopForRouteSelection(
                stopName = "Saint-John Perse",
                allStops = emptyList(),
                downloadedStopsCache = servings,
                servingsByStopName = servings.groupBy { IdelisRepository.getCanonicalStopName(it.stopName).lowercase() }
            )
            assertEquals("Lycée Saint John Perse", matchedFromCache.stopName)
            assertEquals("STJOHNPERSE", matchedFromCache.parentStation)
            assertEquals(43.3142, matchedFromCache.stopLat, 0.0001)

            // getPoleNameForStop retrouve aussi le pôle officiel à partir du nom abrégé
            IdelisRepository.globalDownloadedStopsCache = servings
            IdelisRepository.globalServingsByStopName = servings.groupBy {
                IdelisRepository.getCanonicalStopName(it.stopName).lowercase()
            }
            val bareStop = GtfsStop(stopId = "tmp", stopName = "Saint-John Perse", stopLat = 0.0, stopLon = 0.0, parentStation = null)
            assertEquals("STJOHNPERSE", repo.getPoleNameForStop(bareStop))
        } finally {
            db.close()
        }
    }

    @Test
    fun `RouteStopsRepository reuses Lycee Saint John Perse GPS coordinates for Saint-John Perse ETA`() {
        GtfsScheduleIndex.resetForTesting()
        val servings = listOf(
            StopServing(1, "Facultés", "FAC", "T3", "Lescar", 1, "Pau", 43.3130, -0.3640),
            StopServing(2, "Lycée Saint John Perse", "STJOHNPERSE", "T4", "Lons", 1, "Pau", 43.3142, -0.3651),
            StopServing(3, "Catherine de Bourbon", "BOURBON", "F", "Hôpital", 1, "Pau", 43.3155, -0.3550),
            // Distant (~2.6 km) pour distinguer nettement du repli par défaut 2 min
            StopServing(4, "PAU Cité Multimédia", "CITE", "T1", "Cité", 1, "Pau", 43.3190, -0.3300)
        )
        IdelisRepository.globalDownloadedStopsCache = servings
        IdelisRepository.globalServingsByStopName = servings.groupBy {
            IdelisRepository.getCanonicalStopName(it.stopName).lowercase()
        }

        val repo = RouteStopsRepository()
        val dep = DepartureComparison(
            id = "ov_a",
            lineRef = "OVALIGNE",
            lineName = "Ovaligne",
            destinationName = "Stade du Hameau (Circuit A)",
            routeColorHex = "005A2B",
            routeTextColorHex = "FFFFFF",
            aimedDepartureTimeFormatted = "",
            expectedDepartureTimeFormatted = "15:00",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            isDelayIndeterminate = true,
            minutesUntilDeparture = 5L,
            comparisonLabel = ""
        )
        val detail = repo.getRouteDetail(
            departure = dep,
            currentStopName = "Saint-John Perse",
            isTerminusAtTop = false
        )
        val sjpIdx = detail.stops.indexOfFirst { it.stopName == "Saint-John Perse" }
        assertTrue(sjpIdx >= 0)
        val catherine = detail.stops.first { it.stopName == "Catherine de Bourbon" }
        assertNotNull(catherine.arrivalTimeFormatted)
        assertTrue(catherine.arrivalTimeFormatted!!.startsWith("~"))
        // Distance Lycée Saint John Perse -> Catherine de Bourbon (~830m) -> ~2.82 min (~15:03), différent du repli 2 min
        assertEquals("~15:03", catherine.arrivalTimeFormatted)
    }
}
