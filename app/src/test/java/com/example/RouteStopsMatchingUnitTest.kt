package com.example

import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.StopServing
import com.example.data.repository.IdelisRepository
import com.example.data.repository.RouteStopsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RouteStopsMatchingUnitTest {

    private val prevStops = IdelisRepository.globalDownloadedStopsCache
    private val prevServings = IdelisRepository.globalServingsByStopName

    @After
    fun tearDown() {
        GtfsScheduleIndex.resetForTesting()
        IdelisRepository.globalDownloadedStopsCache = prevStops
        IdelisRepository.globalServingsByStopName = prevServings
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
    fun `blank intermediate GTFS stop_times are interpolated and shifted by real-time delay`() {
        val targetCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 10)
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 0)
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
                """.trimIndent(),
                // S2, S3 et S4 n'ont pas d'horaires explicites (non-timepoints) -> doivent être interpolés
                "stop_times.txt" to """
                    trip_id,arrival_time,departure_time,stop_id,stop_sequence
                    TRIP_1015,10:07:00,10:07:00,S1,1
                    TRIP_1015,,,S2,2
                    TRIP_1015,,,S3,3
                    TRIP_1015,,,S4,4
                    TRIP_1015,10:23:00,10:23:00,S5,5
                """.trimIndent()
            )
        )

        val snapshot = GtfsScheduleIndex.updateFromZipBytes(zipBytes, targetCal)
        assertNotNull(snapshot)

        val repo = RouteStopsRepository()
        val dep = DepartureComparison(
            id = "live_f_1015",
            lineRef = "Ligne F",
            lineName = "Fébus",
            destinationName = "PAU Hôpital F. Mitterrand (Quai B)",
            routeColorHex = "F18700",
            routeTextColorHex = "121212",
            aimedDepartureTimeFormatted = "10:15",
            expectedDepartureTimeFormatted = "10:18",
            delayMinutes = 3,
            status = DepartureStatus.DELAYED,
            isRealTime = true,
            minutesUntilDeparture = 18L,
            comparisonLabel = "Prévu 10:15 ➔ 10:18 (+3 min)"
        )

        val detail = repo.getRouteDetail(
            departure = dep,
            currentStopName = "Pôle Bosquet",
            isTerminusAtTop = false
        )
        assertEquals(5, detail.totalStopsCount)
        val bySeq = detail.stops.associateBy { it.sequenceIndex }

        assertNull(bySeq[1]!!.arrivalTimeFormatted)
        assertNull(bySeq[2]!!.arrivalTimeFormatted)
        assertEquals("10:18", bySeq[3]!!.arrivalTimeFormatted)
        assertEquals("10:22", bySeq[4]!!.arrivalTimeFormatted)
        assertEquals("10:26", bySeq[5]!!.arrivalTimeFormatted)
        assertTrue(bySeq[4]!!.isArrivalRealTime)
        assertTrue(bySeq[5]!!.isArrivalRealTime)
    }

    @Test
    fun `inactive trips sampled evenly through evening and relative delta fallback preserves next-stop arrivals`() {
        val targetCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 15) // Dimanche (aucun service SRV_SEM actif)
            set(Calendar.HOUR_OF_DAY, 21)
            set(Calendar.MINUTE, 10)
            set(Calendar.SECOND, 0)
        }

        val tripsCsv = StringBuilder("route_id,service_id,trip_id,trip_headsign,direction_id\n")
        val stopTimesCsv = StringBuilder("trip_id,arrival_time,departure_time,stop_id,stop_sequence\n")
        // 30 courses du matin au soir sous un service expiré (donc inactif aujourd'hui -> isActive = false)
        for (i in 0 until 30) {
            val tripId = "TRIP_$i"
            val baseHour = 6 + (i / 2)
            val baseMin = (i % 2) * 30
            val t1 = String.format("%02d:%02d:00", baseHour, baseMin)
            val t2MinTotal = baseHour * 60 + baseMin + 5
            val t3MinTotal = baseHour * 60 + baseMin + 12
            val t2 = String.format("%02d:%02d:00", t2MinTotal / 60, t2MinTotal % 60)
            val t3 = String.format("%02d:%02d:00", t3MinTotal / 60, t3MinTotal % 60)
            tripsCsv.append("R_5,SRV_EXPIRED,$tripId,MAZERES-LEZONS L'Arriou,0\n")
            stopTimesCsv.append("$tripId,$t1,$t1,S1,1\n")
            stopTimesCsv.append("$tripId,$t2,$t2,S2,2\n")
            stopTimesCsv.append("$tripId,$t3,$t3,S3,3\n")
        }

        val zipBytes = buildGtfsZipBytes(
            mapOf(
                "routes.txt" to """
                    route_id,route_short_name,route_long_name,route_color,route_text_color
                    R_5,5,Ligne 5,F193BD,FFFFFF
                """.trimIndent(),
                "stops.txt" to """
                    stop_id,stop_name
                    S1,Pl. de Verdun
                    S2,Pôle Bosquet
                    S3,MAZERES-LEZONS L'Arriou
                """.trimIndent(),
                "calendar.txt" to """
                    service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                    SRV_EXPIRED,1,1,1,1,1,0,0,20240101,20240131
                """.trimIndent(),
                "trips.txt" to tripsCsv.toString(),
                "stop_times.txt" to stopTimesCsv.toString()
            )
        )

        assertNotNull(GtfsScheduleIndex.updateFromZipBytes(zipBytes, targetCal))

        val repo = RouteStopsRepository()
        // Bus réel à 23:15 (plus de 2h après la dernière course de 20:35) -> repli relatif inter-arrêts (+7 min entre S2 et S3)
        val lateDep = DepartureComparison(
            id = "live_5_late",
            lineRef = "5",
            lineName = "Ligne 5",
            destinationName = "MAZERES-LEZONS L'Arriou",
            routeColorHex = "F193BD",
            routeTextColorHex = "FFFFFF",
            aimedDepartureTimeFormatted = "23:15",
            expectedDepartureTimeFormatted = "23:15",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            isDelayIndeterminate = true,
            minutesUntilDeparture = 5L,
            comparisonLabel = "Prévu 23:15 ➔ 23:15"
        )

        val detail = repo.getRouteDetail(
            departure = lateDep,
            currentStopName = "Bosquet",
            isTerminusAtTop = false
        )
        val bySeq = detail.stops.associateBy { it.sequenceIndex }
        assertNull(bySeq[1]!!.arrivalTimeFormatted)
        assertEquals("23:15", bySeq[2]!!.arrivalTimeFormatted)
        assertEquals("23:22", bySeq[3]!!.arrivalTimeFormatted)
    }

    @Test
    fun `OpenDataSoft fallback estimates upcoming arrival times when GTFS is not loaded`() {
        GtfsScheduleIndex.resetForTesting()
        IdelisRepository.globalDownloadedStopsCache = listOf(
            StopServing(1, "PAU Gare de Pau", "Gare de Pau", "F", "PAU Hôpital F. Mitterrand", 1, "Pau", 43.2928, -0.3705),
            StopServing(2, "Pôle Bosquet", "Bosquet", "F", "PAU Hôpital F. Mitterrand", 1, "Pau", 43.2995, -0.3668),
            StopServing(3, "PAU Hôpital F. Mitterrand", "Hôpital", "F", "PAU Hôpital F. Mitterrand", 1, "Pau", 43.3256, -0.3475)
        )
        IdelisRepository.globalServingsByStopName = IdelisRepository.globalDownloadedStopsCache
            .groupBy { IdelisRepository.getCanonicalStopName(it.stopName).lowercase() }

        val repo = RouteStopsRepository()
        val dep = DepartureComparison(
            id = "live_f_opendata",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "PAU Hôpital F. Mitterrand",
            routeColorHex = "F18700",
            routeTextColorHex = "121212",
            aimedDepartureTimeFormatted = "15:10",
            expectedDepartureTimeFormatted = "15:10",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            isDelayIndeterminate = true,
            minutesUntilDeparture = 4L,
            comparisonLabel = "Prévu 15:10 ➔ 15:10"
        )

        val detail = repo.getRouteDetail(
            departure = dep,
            currentStopName = "Place d'Espagne",
            isTerminusAtTop = false
        )
        val currentIdx = detail.stops.indexOfFirst { it.isCurrentStop }
        assertTrue(currentIdx >= 0)
        assertEquals("15:10", detail.stops[currentIdx].arrivalTimeFormatted)
        assertFalse(detail.stops[currentIdx].isArrivalRealTime)

        val upcoming = detail.stops.drop(currentIdx + 1)
        assertTrue(upcoming.isNotEmpty())
        assertTrue(upcoming.all { it.arrivalTimeFormatted?.startsWith("~") == true })
    }

    @Test
    fun `clearCachedZipBytes frees heap while zip provider rehydrates on day rollover`() {
        val day1Cal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 10)
            set(Calendar.HOUR_OF_DAY, 8)
            set(Calendar.MINUTE, 0)
        }
        val day2Cal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.MARCH)
            set(Calendar.DAY_OF_MONTH, 11)
            set(Calendar.HOUR_OF_DAY, 8)
            set(Calendar.MINUTE, 0)
        }

        val zipBytes = buildGtfsZipBytes(
            mapOf(
                "routes.txt" to "route_id,route_short_name,route_long_name,route_color,route_text_color\nR_F,F,Fébus,F18700,121212",
                "stops.txt" to "stop_id,stop_name\nS1,Saragosse",
                "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nSRV_SEM,1,1,1,1,1,0,0,20260101,20261231",
                "trips.txt" to "route_id,service_id,trip_id,trip_headsign,direction_id\nR_F,SRV_SEM,T1,Gare de Pau,0",
                "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nT1,08:15:00,08:15:00,S1,1"
            )
        )

        var providerCalls = 0
        GtfsScheduleIndex.registerZipBytesProvider {
            providerCalls++
            zipBytes
        }
        val snap = GtfsScheduleIndex.updateFromZipBytes(zipBytes, day1Cal)
        assertNotNull(snap)
        // Quand canonicalLower == normalizedKey ("saragosse"), aucune liste dupliquée n'est allouée dans departuresByNormalizedStop
        assertFalse(snap!!.departuresByNormalizedStop.containsKey("saragosse"))

        GtfsScheduleIndex.clearCachedZipBytes()
        assertNull(GtfsScheduleIndex.getCachedZipBytes())

        // Jour 1 : lecture sans réhydratation
        val day1Deps = GtfsScheduleIndex.getDeparturesForStop("Saragosse", targetCal = day1Cal)
        assertEquals(1, day1Deps.size)
        assertEquals(0, providerCalls)

        // Jour 2 : bascule minuit -> réhydratation automatique sans conserver le ZIP en RAM ensuite
        val day2Deps = GtfsScheduleIndex.getDeparturesForStop("Saragosse", targetCal = day2Cal)
        assertEquals(1, day2Deps.size)
        assertEquals(1, providerCalls)
        assertNull(GtfsScheduleIndex.getCachedZipBytes())

        // Vérification du parseur rapide d'horaires
        assertEquals(495, GtfsScheduleIndex.parseTimeToMinutesOfDay(" 08:15:30 "))
        assertEquals(1510, GtfsScheduleIndex.parseTimeToMinutesOfDay("25:10:00"))
        assertNull(GtfsScheduleIndex.parseTimeToMinutesOfDay("invalid"))
        assertNull(GtfsScheduleIndex.parseTimeToMinutesOfDay(""))
    }
}
